package app.megadownloader.core.crypto

import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CryptoTest {
    /**
     * 유지보수 중인 MEGA 구현 megajs 1.3.10으로 암호화해 얻은 값. 평문은 [plain]과 같은 규칙으로 만들었다.
     *
     * megajs는 크기가 청크 경계와 정확히 같으면 빈 청크를 하나 더 합산한다. MEGA SDK와 go-mega는 그러지 않으므로
     * 그런 크기의 [mac]은 go-mega로 계산한 값을 쓴다.
     */
    private class Vector(val size: Int, val key: String, val cipherSha256: String, val mac: String? = null)

    private val vectors = listOf(
        Vector(5, "EBAQEBAQEBAfYe0DzclVdxAREhMUFRYXF2jnCMHEW3g", "66f5865f384a625aa64f9c6e77e4da27368effc5647d1fbdb10d77f8d856660a"),
        Vector(16, "EBAQEBAQEBBwxWXe-V7AcxAREhMUFRYXeMxv1fVTznw", "209185e50e1c8b72288e350f35e03089cabf77f9077375075e057eaddc0c452f"),
        Vector(100_000, "EBAQEBAQEBAQzkn_XEV9ARAREhMUFRYXGMdD9FBIcw4", "ddb5515ffdd5835249ea90ce8cc6abe97c3fb8fc5e31720ade057039fa7d335b"),
        Vector(131_072, "EBAQEBAQEBDBZdk2b6EozBAREhMUFRYXyWzTPWOsJsM", "88c0abcff6ccc39dadef9cd565b402df649d81011d7862ef25d8b7ba72aca242", mac = "nRe3PV-R2ws"),
        Vector(131_073, "EBAQEBAQEBBuKhsdaVSlPRAREhMUFRYXZiMRFmVZqzI", "8bf165806f042dd15b42bdc70376a2632353dbfad8596161f89d0b5cba554efe"),
        Vector(393_216, "EBAQEBAQEBB8jx5BNCUlKBAREhMUFRYXdIYUSjgoKyc", "d843a6e5743231db73c7e4748e5764a67cbd7382b725cd553f353bdd991bb274", mac = "Tkw9ewqXKmg"),
        Vector(3_500_000, "EBAQEBAQEBAebG-7r3PlHhAREhMUFRYXFmVlsKN-6xE", "42b15aa374be8cbe7fd8e1c31e30917c29c211a79e82d17009590f0b606d7445"),
    )

    private fun plain(size: Int) = ByteArray(size) { i -> (i * 31 + (i ushr 8) * 7 + 5).toByte() }

    @Test
    fun `CTR output equals megajs`() {
        for (vector in vectors) {
            val key = requireNotNull(FileKey.parse(vector.key))
            val data = plain(vector.size)
            // CTR은 암호화와 복호화가 같은 연산이다.
            CtrCipher(key, 0).process(data, 0, data.size, last = true)
            assertEquals("크기 ${vector.size}", vector.cipherSha256, sha256(data))
        }
    }

    @Test
    fun `CTR can start in the middle`() {
        val key = requireNotNull(FileKey.parse(vectors.last().key))
        val whole = plain(200_000).also { CtrCipher(key, 0).process(it, 0, it.size, last = true) }
        for (offset in listOf(16, 4096, 65_536, 131_072, 199_984)) {
            val part = plain(200_000).copyOfRange(offset, 200_000)
            CtrCipher(key, offset.toLong()).process(part, 0, part.size, last = true)
            assertArrayEquals("위치 $offset", whole.copyOfRange(offset, 200_000), part)
        }
    }

    @Test
    fun `CTR counter is right beyond 4 GB`() {
        val key = requireNotNull(FileKey.parse(vectors.last().key))
        val offset = 5L * 1024 * 1024 * 1024
        // 카운터 하나만큼 앞에서 시작한 결과의 둘째 블록과 같아야 한다.
        val fromBefore = ByteArray(48).also { CtrCipher(key, offset - 16).process(it, 0, it.size, last = true) }
        val fromHere = ByteArray(32).also { CtrCipher(key, offset).process(it, 0, it.size, last = true) }
        assertArrayEquals(fromBefore.copyOfRange(16, 48), fromHere)
        assertNotNull(fromHere.firstOrNull { it != 0.toByte() })
    }

    @Test
    fun `MAC equals other implementations`() {
        for (vector in vectors) {
            val key = requireNotNull(FileKey.parse(vector.key))
            val expected = vector.mac?.let(Base64Url::decode) ?: key.metaMac
            assertArrayEquals("크기 ${vector.size}", expected, MegaMac.compute(plain(vector.size).inputStream(), key))
        }
    }

    @Test
    fun `MAC changes when one byte differs`() {
        val vector = vectors.last()
        val key = requireNotNull(FileKey.parse(vector.key))
        val damaged = plain(vector.size).also { it[2_000_000] = (it[2_000_000] + 1).toByte() }
        val mac = MegaMac.compute(damaged.inputStream(), key)
        assertEquals(false, key.metaMac.contentEquals(mac))
    }

    @Test
    fun `file names survive a round trip`() {
        val key = Base64Url.decode(vectors.first().key)
        for (name in listOf("영화 \"특별판\" \\ (2024).mkv", "a", "emoji 🎬.mp4")) {
            assertEquals(name, MegaCrypto.decryptName(MegaCrypto.encryptName(name, key), key))
        }
        assertNull(MegaCrypto.decryptName(MegaCrypto.encryptName("a.txt", key), ByteArray(32) { 9 }))
        assertNull(MegaCrypto.decryptName(ByteArray(0), key))
    }

    @Test
    fun `finds the name in malformed attributes`() {
        assertEquals("a b.zip", MegaCrypto.parseName("MEGA{\"n\" : \"a b.zip\",}".toByteArray()))
        assertNull(MegaCrypto.parseName("GEMA{\"n\":\"x\"}".toByteArray()))
    }

    @Test
    fun `hashcash answer equals megajs`() {
        val token = "ImXaughy_DrvFp0Hk2XlkPDLyO1GwqeYTIpkKAPP2Wy0eASmPPIqefbKRpJowp7p"
        assertEquals("1:$token:AQAAAA", MegaCrypto.solveHashcash("1:255:1716000000:$token"))
        assertNull(MegaCrypto.solveHashcash("2:255:1716000000:$token"))
        assertNull(MegaCrypto.solveHashcash("엉뚱한 값"))
        assertNull(MegaCrypto.solveHashcash("1:0:1716000000:$token", cancelled = { true }))
    }

    @Test
    fun `Base64 accepts padding and the standard alphabet`() {
        val data = ByteArray(33) { (it * 37).toByte() }
        for (size in 0..33) {
            val part = data.copyOf(size)
            val text = Base64Url.encode(part)
            assertArrayEquals(part, Base64Url.decode(text))
            assertArrayEquals(part, Base64Url.decode(text.replace('-', '+').replace('_', '/') + "=="))
        }
    }

    private fun sha256(data: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
