package app.megadownloader.core.link

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.link.MegaLink.Kind
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

/**
 * MEGA 유료 계정이 만들 수 있는 비밀번호 보호 링크(`mega.nz/#P!...`).
 *
 * 구조: 알고리즘(1) | 종류(1, 0=폴더 1=파일) | 공개 핸들(6) | salt(32) | 암호화된 키(16 또는 32) | HMAC-SHA256(32)
 */
object ProtectedLink {
    private const val HEADER = 1 + 1 + 6 + 32
    private const val MAC_SIZE = 32
    private const val ITERATIONS = 100_000

    sealed interface Result {
        data class Success(val link: MegaLink) : Result
        data object WrongPassword : Result
        data object Unsupported : Result
    }

    /** PBKDF2 때문에 수백 ms가 걸릴 수 있으므로 백그라운드에서 호출한다. */
    fun unlock(payload: String, password: String): Result {
        val data = Base64Url.decode(payload)
        if (data.size < HEADER) return Result.Unsupported
        val algorithm = data[0].toInt()
        val type = data[1].toInt()
        val keySize = when (type) {
            0 -> 16
            1 -> 32
            else -> return Result.Unsupported
        }
        val signed = HEADER + keySize
        if (algorithm !in 1..2 || data.size < signed + MAC_SIZE) return Result.Unsupported
        if (password.isEmpty()) return Result.WrongPassword

        val salt = data.copyOfRange(8, HEADER)
        val derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 512)).encoded
        val macKey = derived.copyOfRange(32, 64)
        val body = data.copyOf(signed)
        // 알고리즘 1은 HMAC의 키와 데이터가 뒤바뀐 초기 웹 클라이언트 형식이다.
        val mac = if (algorithm == 1) hmac(key = body, data = macKey) else hmac(key = macKey, data = body)
        if (!MessageDigest.isEqual(mac, data.copyOfRange(signed, signed + MAC_SIZE))) return Result.WrongPassword

        val key = ByteArray(keySize) { data[HEADER + it] xor derived[it] }
        return Result.Success(
            MegaLink(
                kind = if (type == 0) Kind.FOLDER else Kind.FILE,
                id = Base64Url.encode(data.copyOfRange(2, 8)),
                key = Base64Url.encode(key),
            ),
        )
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, algorithm))
            doFinal(data)
        }
}
