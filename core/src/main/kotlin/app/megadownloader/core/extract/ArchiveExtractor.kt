package app.megadownloader.core.extract

import app.megadownloader.core.queue.ExtractResult
import app.megadownloader.core.util.FileNames
import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import com.github.junrar.exception.InitDeciphererFailedException
import com.github.junrar.exception.MissingNextVolumeException
import com.github.junrar.exception.RarException
import com.github.junrar.exception.UnsupportedDictionarySizeException
import com.github.junrar.exception.UnsupportedRarEncryptedException
import com.github.junrar.exception.UnsupportedRarMethodException
import com.github.junrar.exception.UnsupportedRarVersionException
import com.github.junrar.exception.WrongPasswordException
import com.github.junrar.rarfile.BaseBlock
import com.github.junrar.rarfile.EndArcHeader
import com.github.junrar.rarfile.FileHeader
import com.github.junrar.rarfile.rar5.Rar5MainHeader
import com.github.junrar.rarfile.rar5.Rar5RedirType
import com.github.junrar.volume.FileVolume
import com.github.junrar.volume.Volume
import com.github.junrar.volume.VolumeManager
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import org.apache.commons.compress.MemoryLimitException
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.utils.MultiReadOnlySeekableByteChannel

class ExtractException(val result: ExtractResult, message: String?, cause: Throwable? = null) :
    Exception(message, cause)

/**
 * zip, rar(4·5), 7z, tar 계열 압축을 푼다. 분할 압축은 첫 번째 파일을 넘긴다.
 *
 * @param memoryLimit 압축 사전에 쓸 수 있는 메모리(바이트). 이보다 큰 사전이 필요하면 앱이 죽기 전에 포기한다.
 */
class ArchiveExtractor(private val memoryLimit: Long = Runtime.getRuntime().maxMemory() / 2) {
    private val memoryLimitKb = (memoryLimit / 1024).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()

    /**
     * @param destination 새로 만들 폴더. 실패하거나 취소되면 지워진다.
     * @param onProgress 0~1. false를 돌려주면 중단한다.
     * @return 풀린 파일들. 중단했으면 null
     */
    fun extract(archive: File, destination: File, password: String, onProgress: (Float) -> Boolean): List<File>? {
        val name = ArchiveName.of(archive.name)
            ?: throw ExtractException(ExtractResult.UNSUPPORTED, "압축 파일이 아님: ${archive.name}")
        val sink = Sink(destination, onProgress)
        var finished = false
        try {
            when (name.type) {
                ArchiveName.Type.ZIP -> extractZip(archive, password, sink)
                ArchiveName.Type.RAR -> extractRar(archive, name, password, sink)
                ArchiveName.Type.SEVEN_ZIP -> extractSevenZip(archive, name, password, sink)
                ArchiveName.Type.TAR -> extractTar(archive, sink)
            }
            finished = true
            return sink.files
        } catch (_: StoppedException) {
            return null
        } catch (e: ExtractException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw ExtractException(ExtractResult.UNSUPPORTED, "사전 크기가 커서 메모리가 부족함", e)
        } catch (e: MemoryLimitException) {
            throw ExtractException(ExtractResult.UNSUPPORTED, e.message, e)
        } catch (e: IOException) {
            throw ExtractException(ExtractResult.FAILED, e.message, e)
        } catch (e: RuntimeException) {
            // 손상된 압축 파일은 라이브러리 안쪽에서 온갖 런타임 예외를 일으킨다.
            throw ExtractException(ExtractResult.FAILED, e.toString(), e)
        } finally {
            if (!finished) destination.deleteRecursively()
        }
    }

    private class StoppedException : RuntimeException()

    /** 풀린 파일을 목적지 안에만 쓰고 진행률을 알린다. */
    private class Sink(val destination: File, private val onProgress: (Float) -> Boolean) {
        val files = ArrayList<File>()
        private var written = 0L
        private var total = 0L
        private var position = { written }
        private var lastReport = 0L

        /** @param size 풀었을 때의 크기. 진행률은 여기에 견준 쓴 양으로 잰다. */
        fun begin(size: Long) {
            total = size
            destination.mkdirs()
            if (!destination.isDirectory) throw IOException("폴더를 만들 수 없음: $destination")
            if (size > destination.usableSpace) {
                throw ExtractException(ExtractResult.FAILED, "저장 공간 부족: ${size / 1_048_576}MB 필요")
            }
        }

        /** 풀기 전에는 크기를 알 수 없을 때, 압축 파일을 읽은 양으로 진행률을 잰다. */
        fun begin(compressed: Long, position: () -> Long) {
            begin(compressed)
            this.position = position
        }

        /** 이름을 단계마다 다듬으므로 `../`나 절대 경로로 목적지를 벗어날 수 없다. */
        fun resolve(entryName: String): File = File(destination, FileNames.sanitizePath(entryName).ifEmpty { "_" })

        fun directory(entryName: String) {
            resolve(entryName).mkdirs()
        }

        fun file(entryName: String, modified: Long?, write: (OutputStream) -> Unit) {
            val target = resolve(entryName)
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { output -> write(Monitored(output)) }
            if (modified != null && modified > 0) target.setLastModified(modified)
            files += target
        }

        private fun report() {
            if (written - lastReport < REPORT_STEP && lastReport > 0) return
            lastReport = written
            val fraction = if (total > 0) (position().toFloat() / total).coerceIn(0f, 1f) else 0f
            if (!onProgress(fraction)) throw StoppedException()
        }

        private inner class Monitored(private val output: OutputStream) : OutputStream() {
            override fun write(b: Int) {
                output.write(b)
                count(1)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                output.write(b, off, len)
                count(len)
            }

            private fun count(bytes: Int) {
                written += bytes
                report()
            }
        }
    }

    // ---- zip ----

    private fun extractZip(archive: File, password: String, sink: Sink) {
        var encrypted = false
        try {
            ZipFile(archive).use { zip ->
                // 이름을 바이트 그대로 받아 직접 해석한다. 한글 윈도우에서 만든 zip은 대부분 CP949다.
                zip.charset = Charsets.ISO_8859_1
                val headers = zip.fileHeaders
                encrypted = headers.any { it.isEncrypted }
                if (encrypted) {
                    if (password.isEmpty()) throw ExtractException(ExtractResult.WRONG_PASSWORD, "암호가 필요함")
                    zip.setPassword(password.toCharArray())
                }
                val names = decodeNames(headers.map { it.fileName.toByteArray(Charsets.ISO_8859_1) to it.isFileNameUTF8Encoded })
                sink.begin(headers.sumOf { it.uncompressedSize.coerceAtLeast(0) })
                headers.forEachIndexed { index, header ->
                    if (header.isDirectory) {
                        sink.directory(names[index])
                    } else {
                        zip.getInputStream(header).use { input ->
                            sink.file(names[index], header.lastModifiedTimeEpoch) { input.copyTo(it, BUFFER) }
                        }
                    }
                }
            }
        } catch (e: ZipException) {
            throw ExtractException(
                when (e.type) {
                    ZipException.Type.WRONG_PASSWORD -> ExtractResult.WRONG_PASSWORD
                    // 옛 zip 암호는 256번에 한 번꼴로 틀린 암호를 통과시키고, 그때는 CRC가 맞지 않는다.
                    ZipException.Type.CHECKSUM_MISMATCH ->
                        if (encrypted) ExtractResult.WRONG_PASSWORD else ExtractResult.FAILED
                    ZipException.Type.UNSUPPORTED_ENCRYPTION, ZipException.Type.UNKNOWN_COMPRESSION_METHOD ->
                        ExtractResult.UNSUPPORTED
                    else -> ExtractResult.FAILED
                },
                e.message,
                e,
            )
        }
    }

    // ---- rar ----

    private fun extractRar(archive: File, name: ArchiveName, password: String, sink: Sink) {
        val options = ArchiveOptions.builder()
            .maxDictionarySize(memoryLimit)
            .apply { if (password.isNotEmpty()) password(password) }
            .build()
        val volumes = RarVolumes(archive, name)
        var encrypted = hasEncryptedRar4Headers(archive)
        try {
            Archive(volumes, options).use { rar ->
                sink.begin(volumes.size) { volumes.finished + rar.channel.position }
                var found = false
                while (true) {
                    // 목록에는 지금 열린 볼륨의 항목만 있다. 두 볼륨에 걸친 파일을 풀면 라이브러리가 다음 볼륨으로
                    // 넘어가지만, 파일이 볼륨 끝에서 딱 끝났으면 직접 넘겨야 그 뒤의 파일을 놓치지 않는다.
                    val header = rar.nextFileHeader()
                    if (header == null) {
                        if (!rar.continuesInNextVolume()) break
                        rar.volume = volumes.nextVolume(rar, rar.volume)
                        continue
                    }
                    found = true
                    if (header.isSplitBefore) continue
                    if (header.isEncrypted) {
                        encrypted = true
                        if (password.isEmpty()) throw ExtractException(ExtractResult.WRONG_PASSWORD, "암호가 필요함")
                    }
                    extractRarEntry(rar, header, sink)
                }
                if (!found && encrypted) throw ExtractException(ExtractResult.WRONG_PASSWORD, "목록을 풀 수 없음")
                if (!found || rar.headerFailures.any { it.isTerminal }) {
                    throw ExtractException(ExtractResult.FAILED, "비어 있거나 손상된 rar")
                }
            }
        } catch (e: RarException) {
            // 파일을 쓰다가 난 오류나 중단 요청도 이 예외로 감싸여 나온다.
            val causes = generateSequence<Throwable>(e) { it.cause }
            causes.firstOrNull { it is StoppedException || it is ExtractException || it is OutOfMemoryError }?.let { throw it }
            throw ExtractException(
                when {
                    e is WrongPasswordException || e is InitDeciphererFailedException -> ExtractResult.WRONG_PASSWORD
                    e is UnsupportedRarEncryptedException ->
                        if (password.isEmpty()) ExtractResult.WRONG_PASSWORD else ExtractResult.UNSUPPORTED
                    e is UnsupportedRarVersionException || e is UnsupportedRarMethodException ||
                        e is UnsupportedDictionarySizeException -> ExtractResult.UNSUPPORTED
                    e is MissingNextVolumeException || causes.any { it is IOException } -> ExtractResult.FAILED
                    // RAR4에는 암호 확인 값이 없어, 암호가 틀리면 손상된 파일처럼 보인다.
                    encrypted -> ExtractResult.WRONG_PASSWORD
                    else -> ExtractResult.FAILED
                },
                causes.mapNotNull { it.message }.lastOrNull() ?: e.javaClass.simpleName,
                e,
            )
        }
    }

    /** 다음 분할 파일을 이름의 번호로 찾는다. 대소문자나 자릿수가 달라도 괜찮다. */
    private class RarVolumes(private val first: File, private val name: ArchiveName) : VolumeManager {
        private val files = volumesOf(first, name)
        private var number = name.volume

        val size: Long = if (files.size > 1) files.values.sumOf { it.length() } else first.length()

        /** 다 읽은 볼륨들의 크기. */
        var finished = 0L
            private set

        override fun nextVolume(archive: Archive, lastVolume: Volume?): Volume {
            if (lastVolume == null) return FileVolume(archive, first)
            finished += lastVolume.length
            number++
            val next = files[number]
                ?: throw ExtractException(ExtractResult.FAILED, "분할 파일 ${number - name.volume + 1}번이 없음")
            return FileVolume(archive, next)
        }
    }

    private fun Archive.continuesInNextVolume(): Boolean = headers.any { block ->
        when (block) {
            is Rar5MainHeader -> block.isNextVolume
            is EndArcHeader -> block.flags.toInt() and BaseBlock.EARC_NEXT_VOLUME.toInt() != 0
            else -> false
        }
    }

    /** RAR4는 목록까지 암호화하면 암호 없이는 아무것도 읽지 못해, 손상된 파일과 구분하려면 직접 봐야 한다. */
    private fun hasEncryptedRar4Headers(archive: File): Boolean {
        val head = ByteArray(12)
        if (archive.length() < head.size) return false
        DataInputStream(FileInputStream(archive)).use { it.readFully(head) }
        // 서명 7바이트, CRC 2바이트, 종류 1바이트, 플래그 2바이트(리틀 엔디언)
        val signature = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)
        return head.copyOf(7).contentEquals(signature) && head[9].toInt() == 0x73 &&
            head[10].toInt() and BaseBlock.MHD_PASSWORD.toInt() != 0
    }

    private fun extractRarEntry(rar: Archive, header: FileHeader, sink: Sink) {
        val name = header.fileName
        if (header.isDirectory) return sink.directory(name)
        val redirection = header.redirection
        when (redirection?.type) {
            null, Rar5RedirType.NONE ->
                sink.file(name, header.lastModifiedTime?.toMillis()) { rar.extractFile(header, it) }
            // 같은 내용의 파일을 한 번만 담은 경우. 먼저 풀린 파일을 복사한다.
            Rar5RedirType.FILE_COPY, Rar5RedirType.HARDLINK -> {
                val source = sink.resolve(redirection.target)
                if (source.isFile) sink.file(name, null) { output -> source.inputStream().use { it.copyTo(output, BUFFER) } }
            }
            // 심볼릭 링크는 목적지 밖을 가리킬 수 있어 만들지 않는다.
            else -> Unit
        }
    }

    // ---- 7z ----

    private fun extractSevenZip(archive: File, name: ArchiveName, password: String, sink: Sink) {
        try {
            openVolumes(archive, name).use { channel ->
                SevenZFile.builder().setSeekableByteChannel(channel)
                    .setMaxMemoryLimitKiB(memoryLimitKb)
                    .apply { if (password.isNotEmpty()) setPassword(password.toCharArray()) }
                    .get().use { sevenZip ->
                        sink.begin(sevenZip.entries.sumOf { if (it.hasStream()) it.size.coerceAtLeast(0) else 0 })
                        while (true) {
                            val entry = sevenZip.nextEntry ?: break
                            // 7z는 이름을 비워 둘 수 있고, 그때는 압축 파일 이름을 쓰는 것이 관례다.
                            val entryName = entry.name ?: ArchiveName.titleOf(archive.name)
                            if (entry.isDirectory) {
                                sink.directory(entryName)
                                continue
                            }
                            if (entry.isAntiItem) continue
                            val modified = if (entry.hasLastModifiedDate) entry.lastModifiedDate.time else null
                            sink.file(entryName, modified) { output ->
                                if (!entry.hasStream()) return@file
                                val buffer = ByteArray(BUFFER)
                                while (true) {
                                    val read = sevenZip.read(buffer)
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                }
                            }
                        }
                    }
            }
        } catch (e: PasswordRequiredException) {
            throw ExtractException(ExtractResult.WRONG_PASSWORD, e.message, e)
        } catch (e: MemoryLimitException) {
            throw e
        } catch (e: IOException) {
            // 7z도 암호를 따로 확인하지 않아, 틀리면 압축 데이터가 깨진 것처럼 보인다.
            throw ExtractException(
                when {
                    "Unsupported compression method" in e.message.orEmpty() -> ExtractResult.UNSUPPORTED
                    password.isNotEmpty() -> ExtractResult.WRONG_PASSWORD
                    else -> ExtractResult.FAILED
                },
                e.message,
                e,
            )
        }
    }

    private fun openVolumes(archive: File, name: ArchiveName): SeekableByteChannel {
        if (name.volume == 0) return FileInputStream(archive).channel
        val volumes = volumesOf(archive, name)
        for (number in 1..(volumes.keys.maxOrNull() ?: 1)) {
            if (number !in volumes) throw ExtractException(ExtractResult.FAILED, "분할 파일 ${number}번이 없음")
        }
        return MultiReadOnlySeekableByteChannel.forFiles(*volumes.toSortedMap().values.toTypedArray())
    }

    // ---- tar ----

    private fun extractTar(archive: File, sink: Sink) {
        val counter = CountingInputStream(FileInputStream(archive))
        sink.begin(archive.length()) { counter.count }
        val lower = archive.name.lowercase()
        val raw = BufferedInputStream(counter, BUFFER)
        openTar(lower, raw).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                when {
                    entry.isDirectory -> sink.directory(entry.name)
                    entry.isFile && !entry.isLink && !entry.isSymbolicLink ->
                        sink.file(entry.name, entry.lastModifiedTime?.toMillis()) { output ->
                            val buffer = ByteArray(BUFFER)
                            while (true) {
                                val read = tar.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                            }
                        }
                }
            }
        }
    }

    private fun openTar(name: String, raw: InputStream) = TarArchiveInputStream(
        when {
            name.endsWith("gz") -> GzipCompressorInputStream(raw, true)
            name.endsWith("bz2") || name.endsWith("tbz") -> BZip2CompressorInputStream(raw, true)
            name.endsWith("xz") -> XZCompressorInputStream(raw, true, memoryLimitKb)
            else -> raw
        },
    )

    private class CountingInputStream(input: InputStream) : FilterInputStream(input), Closeable {
        var count = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count += it }
    }

    internal companion object {
        const val BUFFER = 64 * 1024
        const val REPORT_STEP = 1L shl 20

        /** 같은 폴더에 있는 분할 파일들을 번호로 찾는다. */
        private fun volumesOf(archive: File, name: ArchiveName): Map<Int, File> =
            archive.absoluteFile.parentFile?.listFiles().orEmpty()
                .mapNotNull { file -> ArchiveName.of(file.name)?.takeIf { it.key == name.key }?.let { it.volume to file } }
                .toMap() + (name.volume to archive)

        private val LEGACY_CHARSETS = listOf("x-windows-949", "EUC-KR", "Shift_JIS", "GBK")
            .mapNotNull { runCatching { Charset.forName(it) }.getOrNull() }

        /**
         * zip 항목 이름을 해석한다. UTF-8 표시가 없는 이름은 실제로 UTF-8인지 확인한 뒤
         * 모든 이름을 무리 없이 풀 수 있는 옛 한글·한자 문자 집합을 고른다.
         */
        fun decodeNames(names: List<Pair<ByteArray, Boolean>>): List<String> {
            // UTF-8이라고 잘못 표시한 압축 프로그램도 있다.
            val marked = names.map { (bytes, utf8) -> utf8 && decodeStrict(bytes, Charsets.UTF_8) != null }
            val unmarked = names.filterIndexed { index, _ -> !marked[index] }.map { it.first }
            val charset = (listOf(Charsets.UTF_8) + LEGACY_CHARSETS)
                .firstOrNull { candidate -> unmarked.all { decodeStrict(it, candidate) != null } }
                ?: Charsets.ISO_8859_1
            return names.mapIndexed { index, (bytes, _) -> String(bytes, if (marked[index]) Charsets.UTF_8 else charset) }
        }

        private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
            charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }
}
