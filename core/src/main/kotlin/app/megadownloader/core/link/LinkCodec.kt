package app.megadownloader.core.link

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.link.MegaLink.Kind
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 원본 MegaDownloader의 `mega://enc?`, `enc2?`, `fenc?`, `fenc2?` 링크.
 *
 * 프로그램에 내장된 고정 키로 `!ID!KEY`를 AES-256-CBC 암호화한 것으로, 비밀 보호가 아니라
 * 링크를 한눈에 알아보지 못하게 가리는 용도다. 원본과 주고받을 수 있도록 같은 값을 쓴다.
 */
object LinkCodec {
    private val IV = byteArrayOf(121, -15, 10, 1, -124, 74, 11, 39, -1, 91, 45, 78, 14, -45, 22, 62)

    private val KEY_1 = passwordBytes("k1o6Al-1kz?!z05y")

    private val KEY_2 = passwordBytes("nYrXa@9Q?1&hCWM\\9(731Bp?t42=!k3.").also { key ->
        val mask = intArrayOf(12, 57, 251, 120, 18, 75, 6, 250, 85)
        for (i in 0 until 160) key[i % 32] = (key[i % 32].toInt() xor mask[i % mask.size]).toByte()
    }

    private val PLAIN = Regex("^!(?:N\\?)?([A-Za-z0-9_-]{8})!([A-Za-z0-9_-]+)(?:=###n=([A-Za-z0-9_-]{8}))?=*$")

    fun encode(link: MegaLink): String? {
        val folder = link.kind == Kind.FOLDER
        val plain = when (link.kind) {
            Kind.FILE -> "!${link.id}!${link.key ?: return null}"
            // 하위 폴더 정보는 이 형식에 담을 수 없다.
            Kind.FOLDER -> if (link.node == null) "!${link.id}!${link.key ?: return null}" else return null
            Kind.FOLDER_FILE -> "!N?${link.node}!${link.key ?: return null}=###n=${link.id}"
            Kind.CRYPTER -> return null
        }
        return "mega://" + (if (folder) "fenc2?" else "enc2?") +
            Base64Url.encode(encrypt(plain.toByteArray(Charsets.US_ASCII), KEY_2))
    }

    fun decode(type: String, payload: String): MegaLink? {
        val folder = type.startsWith("f", ignoreCase = true)
        val data = Base64Url.decode(payload)
        for (key in listOf(KEY_1, KEY_2)) {
            val plain = decrypt(data, key)?.toString(Charsets.US_ASCII) ?: continue
            val match = PLAIN.find(plain) ?: continue
            val (id, fileKey, parent) = match.destructured
            return when {
                parent.isNotEmpty() -> MegaLink(Kind.FOLDER_FILE, id = parent, node = id, key = fileKey)
                folder -> MegaLink(Kind.FOLDER, id = id, key = fileKey)
                else -> MegaLink(Kind.FILE, id = id, key = fileKey)
            }
        }
        return null
    }

    /** 텍스트 안의 공식 MEGA 링크를 모두 인코딩한 링크로 바꾼 목록. */
    fun encodeAll(text: String): List<String> = LinkParser.extract(text)
        .filterIsInstance<ParsedLink.Mega>()
        .mapNotNull { encode(it.link) }

    /** 보관함 내보내기처럼 같은 방식의 암호를 문자열 암호로 쓰는 곳에서 사용한다. */
    fun encryptText(plain: String, password: String): ByteArray =
        encrypt(plain.toByteArray(Charsets.US_ASCII), passwordBytes(password))

    fun decryptText(data: ByteArray, password: String): String? =
        decrypt(data, passwordBytes(password))?.toString(Charsets.US_ASCII)?.replace("\u0000", "")

    private fun encrypt(plain: ByteArray, key: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE, key).doFinal(plain)

    private fun decrypt(data: ByteArray, key: ByteArray): ByteArray? = try {
        cipher(Cipher.DECRYPT_MODE, key).doFinal(data)
    } catch (_: GeneralSecurityException) {
        null
    }

    private fun cipher(mode: Int, key: ByteArray): Cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
        init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(IV))
    }

    /** 32자로 자르거나 `X`로 채운 ASCII 바이트. */
    private fun passwordBytes(password: String): ByteArray =
        password.take(32).padEnd(32, 'X').map { if (it.code < 128) it.code.toByte() else '?'.code.toByte() }.toByteArray()
}
