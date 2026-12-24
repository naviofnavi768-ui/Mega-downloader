package app.megadownloader.core.crypto

/**
 * 32바이트 MEGA 파일 키.
 *
 * 앞 16바이트에는 AES 키가 뒤 16바이트와 XOR된 상태로 들어 있고, 뒤쪽 16바이트는
 * CTR nonce(8바이트)와 파일 전체의 meta-MAC(8바이트)이다.
 */
class FileKey(raw: ByteArray) {
    init {
        require(raw.size == SIZE) { "파일 키는 ${SIZE}바이트여야 합니다: ${raw.size}" }
    }

    private val raw = raw.copyOf()

    val aesKey: ByteArray = ByteArray(16) { i -> (raw[i].toInt() xor raw[i + 16].toInt()).toByte() }
    val nonce: ByteArray = raw.copyOfRange(16, 24)
    val metaMac: ByteArray = raw.copyOfRange(24, 32)

    fun encoded(): String = Base64Url.encode(raw)

    companion object {
        const val SIZE = 32

        /** 32바이트로 해석되지 않으면 null. */
        fun parse(text: String?): FileKey? {
            val bytes = Base64Url.decode(text ?: return null)
            return if (bytes.size == SIZE) FileKey(bytes) else null
        }
    }
}
