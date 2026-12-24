package app.megadownloader.core.crypto

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 파일 본문 이외의 MEGA 암호화 규칙: 노드 키, 속성(파일 이름), API 해시캐시. */
object MegaCrypto {
    private const val BLOCK = 16
    private val ZERO_IV = IvParameterSpec(ByteArray(BLOCK))

    /** 폴더 안의 노드 키는 폴더 키로 16바이트 블록마다 따로 암호화되어 있다. */
    fun decryptNodeKey(encrypted: ByteArray, folderKey: ByteArray): ByteArray =
        Cipher.getInstance("AES/ECB/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(folderKey, "AES"))
            doFinal(encrypted, 0, encrypted.size - encrypted.size % BLOCK)
        }

    /** 파일 키(32바이트)와 폴더 키(16바이트)에서 속성 복호화에 쓰는 AES 키를 얻는다. */
    fun attributeKey(key: ByteArray): ByteArray? = when (key.size) {
        BLOCK -> key
        FileKey.SIZE -> FileKey(key).aesKey
        else -> null
    }

    /** 속성을 풀어 파일 이름을 돌려준다. 키가 틀리면 null. */
    fun decryptName(attributes: ByteArray, key: ByteArray): String? {
        val aesKey = attributeKey(key) ?: return null
        val usable = attributes.size - attributes.size % BLOCK
        if (usable == 0) return null
        val plain = Cipher.getInstance("AES/CBC/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), ZERO_IV)
            doFinal(attributes, 0, usable)
        }
        return parseName(plain)
    }

    internal fun parseName(plain: ByteArray): String? {
        val end = plain.indexOf(0).let { if (it < 0) plain.size else it }
        val text = String(plain, 0, end, Charsets.UTF_8)
        if (!text.startsWith("MEGA{")) return null
        val json = try {
            Json.parseToJsonElement(text.substring(4)) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        json?.get("n")?.let { element ->
            return runCatching { element.jsonPrimitive.contentOrNull }.getOrNull()
        }
        // 일부 서드파티 업로더는 올바르지 않은 JSON을 넣는다. 원본 프로그램과 같은 방식으로 한 번 더 시도한다.
        return NAME_FALLBACK.find(text)?.groupValues?.get(1)
    }

    private val NAME_FALLBACK = Regex("\"n\"[ ]*:[ ]*\"(.*?)\"")

    /** 원하는 이름으로 속성을 만든다. 테스트용 서버에서만 쓴다. */
    fun encryptName(name: String, key: ByteArray): ByteArray {
        val json = JsonObject(mapOf("n" to kotlinx.serialization.json.JsonPrimitive(name)))
        val text = "MEGA$json".toByteArray(Charsets.UTF_8)
        val padded = text.copyOf((text.size + BLOCK - 1) / BLOCK * BLOCK)
        return Cipher.getInstance("AES/CBC/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(requireNotNull(attributeKey(key)), "AES"), ZERO_IV)
            doFinal(padded)
        }
    }

    /**
     * API가 HTTP 402와 함께 요구하는 작업 증명.
     *
     * 4바이트 접두사 뒤에 토큰을 262,144번 이어 붙인 약 12MB의 SHA-256 앞 32비트가
     * 난이도에서 계산한 문턱값 이하가 될 때까지 접두사를 바꿔 가며 시도한다.
     *
     * @param challenge 응답의 `X-Hashcash` 헤더 (`1:난이도:시각:토큰`)
     * @return 다음 요청의 `X-Hashcash` 헤더 값. 형식을 모르거나 취소되면 null
     */
    fun solveHashcash(
        challenge: String,
        start: Int = 0,
        step: Int = 1,
        cancelled: () -> Boolean = { false },
    ): String? {
        val parts = challenge.trim().split(":")
        if (parts.size < 4 || parts[0] != "1") return null
        val easiness = parts[1].toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        val token = parts[3]
        val tokenBytes = Base64Url.decode(token)
        if (tokenBytes.isEmpty() || tokenBytes.size > HASHCASH_SLOT) return null

        val threshold = (((easiness and 63) shl 1) + 1).toLong() shl ((easiness shr 6) * 7 + 3)
        // 12MB를 통째로 들고 있지 않도록 같은 내용의 블록을 반복해서 넣는다.
        val block = ByteArray(HASHCASH_SLOT * HASHCASH_BLOCK_SLOTS)
        for (i in 0 until HASHCASH_BLOCK_SLOTS) tokenBytes.copyInto(block, i * HASHCASH_SLOT)
        val rounds = HASHCASH_REPEAT / HASHCASH_BLOCK_SLOTS

        val digest = MessageDigest.getInstance("SHA-256")
        val prefix = ByteArray(4)
        var candidate = start
        while (!cancelled()) {
            for (i in 0 until 4) prefix[i] = (candidate ushr (8 * i)).toByte()
            digest.update(prefix)
            repeat(rounds) { digest.update(block) }
            val hash = digest.digest()
            val head = ((hash[0].toLong() and 0xFF) shl 24) or ((hash[1].toLong() and 0xFF) shl 16) or
                ((hash[2].toLong() and 0xFF) shl 8) or (hash[3].toLong() and 0xFF)
            if (head <= threshold) return "1:$token:${Base64Url.encode(prefix)}"
            candidate += step
        }
        return null
    }

    private const val HASHCASH_SLOT = 48
    private const val HASHCASH_REPEAT = 262_144
    private const val HASHCASH_BLOCK_SLOTS = 1024
}
