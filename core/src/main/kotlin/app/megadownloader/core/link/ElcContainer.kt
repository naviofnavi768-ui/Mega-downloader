package app.megadownloader.core.link

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.link.MegaLink.Kind
import app.megadownloader.core.settings.ElcAccount
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 여러 링크를 하나로 묶어 가리는 원본 MegaDownloader의 `mega://elc?` 컨테이너.
 *
 * 구조(리틀 엔디언): 압축 표시(1) | 길이(4) 암호문 | 길이(2) 서버 주소 | 길이(2) 키 문자열
 *
 * 서버 주소 자리에 [LOCAL]이나 `REVERSE`가 있으면 키가 뒤집힌 채 함께 들어 있어 누구나 풀 수 있고,
 * 진짜 주소가 있으면 그 서버의 계정으로 키를 풀어 와야 한다.
 */
class ElcContainer private constructor(
    val server: String,
    private val data: ByteArray,
    /** 서버에 보내 풀어야 하는 키. [needsServer]가 아니면 바로 쓸 수 있는 키다. */
    val lockedKey: String,
) {
    val needsServer: Boolean get() = server != LOCAL && server != LOCAL_OLD

    /** @return 안에 든 링크. 키가 맞지 않으면 null */
    fun open(serverKey: String? = null): List<MegaLink>? {
        val key = serverKey ?: if (needsServer) return null else lockedKey.reversed()
        val plain = try {
            cipher(Cipher.DECRYPT_MODE, Base64.getDecoder().decode(key.trim())).doFinal(data)
        } catch (_: GeneralSecurityException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        val end = plain.indexOf(0).let { if (it < 0) plain.size else it }
        return String(plain, 0, end, Charsets.UTF_8).split('|')
            .mapNotNull { LinkParser.parseOne("mega://" + it.trim()) }
            .map { it.copy(hidden = true) }
            .takeIf { it.isNotEmpty() }
    }

    companion object {
        const val LOCAL = "HIDDEN"
        private const val LOCAL_OLD = "REVERSE"
        private const val GZIPPED = 112
        private const val RAW = 185
        private const val KEY_SIZE = 24
        private const val BLOCK = 16
        private const val MAX_SIZE = 8 * 1024 * 1024

        /** 형식에 맞지 않으면 null. */
        fun parse(payload: String): ElcContainer? {
            val bytes = Base64Url.decode(payload)
            if (bytes.size < 10) return null
            val body = bytes.copyOfRange(1, bytes.size)
            val content = when (bytes[0].toInt() and 0xFF) {
                GZIPPED -> gunzip(body) ?: return null
                RAW -> body
                else -> return null
            }
            return try {
                val buffer = ByteBuffer.wrap(content).order(ByteOrder.LITTLE_ENDIAN)
                val data = buffer.take(buffer.int)
                val server = buffer.take(buffer.short.toInt()).toString(Charsets.UTF_8)
                val key = buffer.take(buffer.short.toInt()).toString(Charsets.UTF_8)
                ElcContainer(server, data, key)
            } catch (_: BufferUnderflowException) {
                null
            }
        }

        /**
         * 링크들을 담은 `mega://elc?` 주소를 만든다.
         *
         * @param server 비워 두면 누구나 풀 수 있는 컨테이너가 된다.
         * @param lock 새로 만든 키를 서버가 잠근 형태로 바꾼다. [server]가 있을 때만 부른다.
         */
        inline fun create(links: List<MegaLink>, server: String? = null, lock: (String) -> String = { it }): String {
            val key = newKey()
            val locked = if (server == null) key.reversed() else lock(key)
            return pack(links, server ?: LOCAL, key, locked)
        }

        @PublishedApi
        internal fun newKey(): String =
            Base64.getEncoder().encodeToString(ByteArray(KEY_SIZE).also(SecureRandom()::nextBytes))

        @PublishedApi
        internal fun pack(links: List<MegaLink>, server: String, key: String, locked: String): String {
            val plain = links.mapNotNull(::describe).joinToString("|").toByteArray(Charsets.UTF_8)
            val padded = plain.copyOf((plain.size + BLOCK - 1) / BLOCK * BLOCK)
            val data = cipher(Cipher.ENCRYPT_MODE, Base64.getDecoder().decode(key)).doFinal(padded)
            val address = server.toByteArray(Charsets.UTF_8)
            val keyBytes = locked.toByteArray(Charsets.UTF_8)
            val raw = ByteBuffer.allocate(4 + data.size + 2 + address.size + 2 + keyBytes.size)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(data.size).put(data)
                .putShort(address.size.toShort()).put(address)
                .putShort(keyBytes.size.toShort()).put(keyBytes)
                .array()
            val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(raw) } }.toByteArray()
            val packed = if (zipped.size < raw.size) byteArrayOf(GZIPPED.toByte()) + zipped else byteArrayOf(RAW.toByte()) + raw
            return "mega://elc?" + Base64Url.encode(packed)
        }

        private fun describe(link: MegaLink): String? = when (link.kind) {
            Kind.FILE -> link.key?.let { "#!${link.id}!$it" }
            Kind.FOLDER -> link.key?.let { key -> "#F!${link.id}!$key" + (link.node?.let { "!$it" } ?: "") }
            Kind.FOLDER_FILE -> link.key?.let { "#!N?${link.node}!$it=###n=${link.id}" }
                ?: link.folderKey?.let { "#F!${link.id}!$it?${link.node}" }
            Kind.CRYPTER -> null
        }

        private fun cipher(mode: Int, key: ByteArray): Cipher {
            require(key.size == KEY_SIZE) { "ELC 키 길이: ${key.size}" }
            val iv = key.copyOfRange(BLOCK, KEY_SIZE).copyOf(BLOCK)
            return Cipher.getInstance("AES/CBC/NoPadding").apply {
                init(mode, SecretKeySpec(key, 0, BLOCK, "AES"), IvParameterSpec(iv))
            }
        }

        private fun ByteBuffer.take(length: Int): ByteArray {
            if (length < 0 || length > remaining()) throw BufferUnderflowException()
            return ByteArray(length).also(::get)
        }

        private fun gunzip(data: ByteArray): ByteArray? = try {
            GZIPInputStream(data.inputStream()).use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_SIZE) return null
                }
                out.toByteArray()
            }
        } catch (_: IOException) {
            null
        }

        private val ACCOUNT = Regex("mega:/{0,3}configelc/?\\?(\\S+)", RegexOption.IGNORE_CASE)

        /** `mega://configelc?주소:사용자:API키[:별칭]`. 값 안의 `:`는 `\:`로 적혀 있다. */
        fun parseAccount(text: String): ElcAccount? {
            val encoded = ACCOUNT.find(text)?.groupValues?.get(1) ?: return null
            val decoded = try {
                URLDecoder.decode(encoded, "UTF-8")
            } catch (_: IllegalArgumentException) {
                return null
            }
            val fields = decoded.split(Regex("(?<!\\\\):")).map { it.replace("\\:", ":").trim() }
            if (fields.size !in 3..4 || fields.take(3).any { it.isEmpty() }) return null
            return ElcAccount(
                alias = fields.getOrNull(3)?.ifEmpty { null } ?: fields[0],
                url = fields[0],
                user = fields[1],
                apiKey = fields[2],
            )
        }
    }
}
