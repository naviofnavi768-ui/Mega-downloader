package app.megadownloader.core.crypto

import java.io.InputStream
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 파일 본문용 AES-128-CTR 복호기. 임의의 16바이트 경계에서 시작할 수 있다.
 *
 * 마지막 조각을 제외하면 항상 16의 배수만큼 넘겨야 한다. 그래야 JCE 구현이 블록 일부를
 * 내부에 붙들고 있더라도 입력과 출력 길이가 어긋나지 않는다.
 */
class CtrCipher(key: FileKey, offset: Long) {
    init {
        require(offset % BLOCK == 0L) { "CTR 시작 위치는 ${BLOCK}의 배수여야 합니다: $offset" }
    }

    private val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
        val iv = ByteBuffer.allocate(BLOCK).put(key.nonce).putLong(offset / BLOCK).array()
        init(Cipher.DECRYPT_MODE, SecretKeySpec(key.aesKey, "AES"), IvParameterSpec(iv))
    }

    /** [length]바이트를 제자리에서 복호화한다. [last]가 아니면 길이는 16의 배수여야 한다. */
    fun process(buffer: ByteArray, offset: Int, length: Int, last: Boolean = false) {
        if (length == 0) return
        val written = if (last) {
            cipher.doFinal(buffer, offset, length, buffer, offset)
        } else {
            require(length % BLOCK == 0) { "블록 단위가 아닌 길이: $length" }
            cipher.update(buffer, offset, length, buffer, offset)
        }
        check(written == length) { "복호화 길이 불일치: $length -> $written" }
    }

    companion object {
        const val BLOCK = 16
    }
}

/**
 * 파일 무결성 검사용 MEGA 청크 MAC.
 *
 * 평문을 128KB, 256KB, … 1MB, 1MB … 크기의 청크로 나누어 각각 CBC-MAC을 구하고,
 * 그 결과를 다시 CBC-MAC으로 합친 뒤 64비트로 접은 값이 파일 키 끝 8바이트와 같아야 한다.
 */
object MegaMac {
    private const val UNIT = 131_072
    private const val MAX_CHUNK = 1_048_576

    /**
     * @param onProgress 지금까지 읽은 바이트 수. false를 돌려주면 중단하고 null을 반환한다.
     */
    fun compute(input: InputStream, key: FileKey, onProgress: (Long) -> Boolean = { true }): ByteArray? {
        val secret = SecretKeySpec(key.aesKey, "AES")
        val chunkIv = IvParameterSpec(key.nonce + key.nonce)
        val chunkCipher = Cipher.getInstance("AES/CBC/NoPadding")
        val fileCipher = Cipher.getInstance("AES/CBC/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, secret, IvParameterSpec(ByteArray(CtrCipher.BLOCK)))
        }
        val buffer = ByteArray(UNIT)
        val output = ByteArray(UNIT + CtrCipher.BLOCK)
        var fileMac = ByteArray(CtrCipher.BLOCK)
        var chunkSize = 0
        var total = 0L

        while (true) {
            chunkSize = minOf(chunkSize + UNIT, MAX_CHUNK)
            chunkCipher.init(Cipher.ENCRYPT_MODE, secret, chunkIv)
            var remaining = chunkSize
            var chunkMac: ByteArray? = null
            while (remaining > 0) {
                val read = input.readFully(buffer, minOf(buffer.size, remaining))
                if (read == 0) break
                // 파일 끝의 모자란 블록은 0으로 채운다.
                val padded = (read + CtrCipher.BLOCK - 1) / CtrCipher.BLOCK * CtrCipher.BLOCK
                buffer.fill(0, read, padded)
                val written = chunkCipher.update(buffer, 0, padded, output, 0)
                chunkMac = output.copyOfRange(written - CtrCipher.BLOCK, written)
                remaining -= read
                total += read
                if (!onProgress(total)) return null
                if (read < buffer.size) break
            }
            if (chunkMac == null) break
            fileMac = fileCipher.update(chunkMac)
            if (remaining > 0) break
        }
        return ByteArray(8) { i ->
            val base = if (i < 4) 0 else 8
            (fileMac[base + i % 4].toInt() xor fileMac[base + 4 + i % 4].toInt()).toByte()
        }
    }

    private fun InputStream.readFully(buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = read(buffer, total, length - total)
            if (read < 0) break
            total += read
        }
        return total
    }
}
