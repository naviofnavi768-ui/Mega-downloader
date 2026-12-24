package app.megadownloader.core.extract

import app.megadownloader.core.queue.ExtractResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** `resources/archives/make.sh`가 rar·7z·tar 같은 실제 도구로 만든 파일을 푼다. */
class ArchiveExtractorTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val destination by lazy { File(temporary.root, "out") }

    private fun fixture(name: String): File {
        val folder = File(temporary.root, "in").apply { mkdirs() }
        val source = File(requireNotNull(javaClass.getResource("/archives")).toURI())
        // 분할 파일은 같은 폴더에 모두 있어야 한다.
        source.listFiles().orEmpty().forEach { it.copyTo(File(folder, it.name), overwrite = true) }
        return File(folder, name)
    }

    private fun extract(name: String, password: String = "") =
        ArchiveExtractor().extract(fixture(name), destination, password) { true }

    private fun assertExtracted(name: String) {
        val found = destination.walkTopDown().filter { it.isFile }.associate { it.relativeTo(destination).path to it.readBytes() }
        assertEquals(name, setOf("읽어보기.txt", "자막/한글 자막.srt", "empty.txt", "noise.bin"), found.keys)
        assertEquals(name, "압축 해제 시험\n", found.getValue("읽어보기.txt").toString(Charsets.UTF_8))
        val subtitle = (1..120).joinToString("") { "$it\n00:00:%02d,000\n${it}번째 자막\n\n".format(it % 60) }
        assertEquals(name, subtitle, found.getValue("자막/한글 자막.srt").toString(Charsets.UTF_8))
        assertEquals(name, 0, found.getValue("empty.txt").size)
        val noise = ByteArrayOutputStream()
        for (i in 1..200) noise.write(MessageDigest.getInstance("SHA-256").digest("$i".toByteArray()))
        assertArrayEquals(name, noise.toByteArray(), found.getValue("noise.bin"))
        assertTrue(name, File(destination, "빈 폴더").isDirectory)
    }

    private fun assertExtracts(name: String, password: String = "") {
        val files = extract(name, password)
        assertExtracted(name)
        assertEquals(name, 4, files?.size)
        assertTrue(destination.deleteRecursively())
    }

    private fun assertFails(name: String, password: String, expected: ExtractResult) {
        val failure = assertThrows(name, ExtractException::class.java) { extract(name, password) }
        assertEquals("$name: ${failure.message}", expected, failure.result)
        assertFalse("$name: 실패한 폴더가 남음", destination.exists())
    }

    @Test
    fun `plain archives of every kind`() {
        for (name in listOf(
            "rar4.rar", "rar4-solid.rar", "rar5.rar", "rar5-solid.rar", "plain.7z", "cp949.zip",
            "plain.tar", "plain.tar.gz", "plain.tar.bz2", "plain.tar.xz",
        )) assertExtracts(name)
    }

    @Test
    fun `split archives`() {
        for (name in listOf("rar4-split.part1.rar", "rar4-old.rar", "rar5-split.part1.rar", "split.7z.001", "split.zip.001")) {
            assertExtracts(name)
        }
    }

    @Test
    fun `file that ends exactly where a volume ends`() {
        val files = extract("rar4-boundary.part1.rar").orEmpty()
        assertEquals(listOf("a.bin", "b.bin"), files.map { it.name })
        assertEquals("b".repeat(100), files[1].readText())
        assertTrue(File(fixture("rar4-boundary.part1.rar").parentFile, "rar4-boundary.part2.rar").delete())
        val failure = assertThrows(ExtractException::class.java) {
            ArchiveExtractor().extract(File(temporary.root, "in/rar4-boundary.part1.rar"), destination, "") { true }
        }
        assertEquals("분할 파일 2번이 없음", failure.message)
    }

    @Test
    fun `password protected archives`() {
        for (name in listOf(
            "rar4-password.rar", "rar4-hidden.rar", "rar5-password.rar", "rar5-hidden.rar",
            "password.7z", "hidden.7z", "password.zip", "old-password.zip",
        )) {
            assertFails(name, "", ExtractResult.WRONG_PASSWORD)
            assertFails(name, "wrong", ExtractResult.WRONG_PASSWORD)
            assertExtracts(name, "secret1")
        }
    }

    @Test
    fun `damaged and missing pieces`() {
        for ((name, password) in mapOf("rar4.rar" to "", "rar5.rar" to "", "plain.7z" to "", "cp949.zip" to "", "plain.tar.gz" to "")) {
            val file = fixture(name)
            val data = file.readBytes()
            file.writeBytes(data.copyOf(data.size / 2))
            val failure = assertThrows(name, ExtractException::class.java) {
                ArchiveExtractor().extract(file, destination, password) { true }
            }
            assertEquals("$name: ${failure.message}", ExtractResult.FAILED, failure.result)
            assertFalse(name, destination.exists())
        }
        for ((first, missing) in mapOf(
            "rar4-split.part1.rar" to "rar4-split.part2.rar",
            "rar5-split.part1.rar" to "rar5-split.part3.rar",
            "split.7z.001" to "split.7z.002",
            "split.zip.001" to "split.zip.002",
        )) {
            val file = fixture(first)
            assertTrue(File(file.parentFile, missing).delete())
            val failure = assertThrows(first, ExtractException::class.java) {
                ArchiveExtractor().extract(file, destination, "") { true }
            }
            assertEquals("$first: ${failure.message}", ExtractResult.FAILED, failure.result)
            assertFalse(first, destination.exists())
        }
    }

    @Test
    fun `stopping removes what was written`() {
        val reports = ArrayList<Float>()
        val result = ArchiveExtractor().extract(fixture("rar5.rar"), destination, "") { reports += it; false }
        assertNull(result)
        assertFalse(destination.exists())
        assertTrue(reports.isNotEmpty())
    }

    @Test
    fun `entries cannot escape the destination`() {
        val folder = temporary.newFolder("evil")
        val zip = File(folder, "evil.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for (name in listOf("../outside.txt", "/absolute.txt", "a/../../b.txt", "..\\windows.txt")) {
                out.putNextEntry(ZipEntry(name))
                out.write(name.toByteArray())
            }
        }
        val tar = File(folder, "evil.tar")
        TarArchiveOutputStream(tar.outputStream()).use { out ->
            out.putArchiveEntry(TarArchiveEntry("link", TarConstants.LF_SYMLINK).apply { linkName = "/" })
            out.closeArchiveEntry()
            for (name in listOf("../outside.txt", "link/through.txt")) {
                out.putArchiveEntry(TarArchiveEntry(name, true).apply { size = name.length.toLong() })
                out.write(name.toByteArray())
                out.closeArchiveEntry()
            }
        }
        for (archive in listOf(zip, tar)) {
            val files = ArchiveExtractor().extract(archive, destination, "") { true }.orEmpty()
            val root = destination.canonicalPath + File.separator
            assertTrue(files.isNotEmpty() && files.all { it.canonicalPath.startsWith(root) })
            assertTrue(destination.deleteRecursively())
        }
        assertEquals(listOf("evil"), temporary.root.list().orEmpty().toList())
    }

    @Test
    fun `archive names and volumes`() {
        val expected = mapOf(
            "movie.rar" to (ArchiveName.Type.RAR to 0), "movie.r00" to (ArchiveName.Type.RAR to 1),
            "movie.part01.rar" to (ArchiveName.Type.RAR to 1), "movie.part12.RAR" to (ArchiveName.Type.RAR to 12),
            "movie.r99" to (ArchiveName.Type.RAR to 100), "movie.s00" to (ArchiveName.Type.RAR to 101),
            "a.zip" to (ArchiveName.Type.ZIP to 0), "a.z01" to (ArchiveName.Type.ZIP to 1),
            "a.zip.003" to (ArchiveName.Type.ZIP to 3), "a.7z.002" to (ArchiveName.Type.SEVEN_ZIP to 2),
            "a.tar.gz" to (ArchiveName.Type.TAR to 0), "a.tgz" to (ArchiveName.Type.TAR to 0),
        )
        for ((name, value) in expected) {
            val parsed = ArchiveName.of(name)
            assertEquals(name, value, parsed?.let { it.type to it.volume })
        }
        assertEquals(ArchiveName.of("Movie.part1.rar")?.key, ArchiveName.of("movie.part2.rar")?.key)
        assertEquals(ArchiveName.of("movie.rar")?.key, ArchiveName.of("movie.r05")?.key)
        // 나뉘지 않는 형식은 이름이 비슷해도 서로 다른 압축 파일이다.
        val tars = listOf("a.tar", "a.tar.gz", "a.tar.xz", "a.tgz")
        assertEquals(tars.size, tars.mapTo(HashSet()) { ArchiveName.of(it)?.key }.size)
        for (name in listOf("movie.mkv", "movie.gz", "rar", "photo.001")) assertNull(name, ArchiveName.of(name))
        assertEquals("영화", ArchiveName.titleOf("영화.part1.rar"))
        assertEquals("a", ArchiveName.titleOf("a.tar.xz"))
    }

    @Test
    fun `legacy names without a marker`() {
        fun decode(vararg names: String, charset: String) =
            ArchiveExtractor.decodeNames(names.map { it.toByteArray(charset(charset)) to false })
        assertEquals(listOf("한글 이름.txt", "뷁.txt"), decode("한글 이름.txt", "뷁.txt", charset = "x-windows-949"))
        assertEquals(listOf("한글 이름.txt"), decode("한글 이름.txt", charset = "UTF-8"))
        assertEquals(listOf("plain.txt"), decode("plain.txt", charset = "US-ASCII"))
        // 앞은 표시가 맞고, 뒤는 UTF-8이라고 잘못 표시한 CP949 이름이다.
        val mixed = listOf("한글".toByteArray() to true, "한글".toByteArray(charset("x-windows-949")) to true)
        assertEquals(listOf("한글", "한글"), ArchiveExtractor.decodeNames(mixed))
    }
}
