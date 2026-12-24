package app.megadownloader.core.link

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.link.MegaLink.Kind
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectedLinkTest {
    private fun protect(algorithm: Int, folder: Boolean, id: ByteArray, key: ByteArray, password: String): String {
        val salt = ByteArray(32) { (it * 3).toByte() }
        val derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, 100_000, 512)).encoded
        val encrypted = ByteArray(key.size) { (key[it].toInt() xor derived[it].toInt()).toByte() }
        val body = byteArrayOf(algorithm.toByte(), if (folder) 0 else 1) + id + salt + encrypted
        val macKey = derived.copyOfRange(32, 64)
        val (hmacKey, hmacData) = if (algorithm == 1) body to macKey else macKey to body
        val mac = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(hmacKey, algorithm.toString())); doFinal(hmacData) }
        return Base64Url.encode(body + mac)
    }

    @Test
    fun `unlocks file and folder links with a password`() {
        val id = byteArrayOf(1, 2, 3, 4, 5, 6)
        for (algorithm in 1..2) {
            for (folder in listOf(true, false)) {
                val key = ByteArray(if (folder) 16 else 32) { (it + 1).toByte() }
                val payload = protect(algorithm, folder, id, key, "비밀번호1!")
                val expected = MegaLink(if (folder) Kind.FOLDER else Kind.FILE, Base64Url.encode(id), Base64Url.encode(key))
                assertEquals(ProtectedLink.Result.Success(expected), ProtectedLink.unlock(payload, "비밀번호1!"))
                assertEquals(ProtectedLink.Result.WrongPassword, ProtectedLink.unlock(payload, "틀림"))
            }
        }
        assertEquals(ProtectedLink.Result.Unsupported, ProtectedLink.unlock("AAAA", "x"))
    }
}
