package app.megadownloader.core.crypto

/**
 * MEGA가 쓰는 패딩 없는 URL-safe Base64.
 *
 * 링크를 손으로 복사하다 보면 패딩이나 표준 알파벳(`+`, `/`)이 섞여 들어오므로 둘 다 받아들이고,
 * 알파벳이 아닌 문자(쉼표, 공백 등)는 건너뛴다.
 */
object Base64Url {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val REVERSE = IntArray(128) { -1 }.also { table ->
        ALPHABET.forEachIndexed { index, c -> table[c.code] = index }
        table['+'.code] = 62
        table['/'.code] = 63
    }

    fun encode(data: ByteArray): String {
        val out = StringBuilder((data.size * 4 + 2) / 3)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            out.append(ALPHABET[b0 ushr 2])
            out.append(ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (i + 1 < data.size) out.append(ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            if (i + 2 < data.size) out.append(ALPHABET[b2 and 0x3F])
            i += 3
        }
        return out.toString()
    }

    fun decode(text: String): ByteArray {
        var bits = 0
        var bitCount = 0
        val out = ByteArray(text.length * 3 / 4 + 1)
        var length = 0
        for (c in text) {
            val value = if (c.code < 128) REVERSE[c.code] else -1
            if (value < 0) continue
            bits = (bits shl 6) or value
            bitCount += 6
            if (bitCount >= 8) {
                bitCount -= 8
                out[length++] = (bits ushr bitCount).toByte()
                bits = bits and ((1 shl bitCount) - 1)
            }
        }
        return out.copyOf(length)
    }
}
