package app.megadownloader.core.api

import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.crypto.FileKey
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * megacrypter 계열 사이트의 공용 API. `{"link":"!a!b","m":"info|dl"}`을 보내면
 * 파일 정보나 MEGA 다운로드 주소를 돌려준다.
 */
internal class CrypterApi(
    private val client: () -> OkHttpClient,
    private val requireHttps: Boolean,
) {
    suspend fun fileInfo(link: MegaLink): RemoteFile {
        val info = request(link, "info")
        val key = info.text("key") ?: throw MegaException(ErrorCode.KEY_MISSING)
        if (FileKey.parse(key) == null) throw MegaException(ErrorCode.KEY_INVALID, "키 길이 ${key.length}")
        val size = info.text("size")?.toLongOrNull() ?: throw MegaException(ErrorCode.SERVER, "파일 크기 없음")
        return RemoteFile(link.copy(key = key), info.text("name") ?: link.id, size)
    }

    suspend fun ticket(link: MegaLink): DownloadTicket {
        val file = fileInfo(link)
        val url = request(link, "dl").text("url") ?: throw MegaException(ErrorCode.TEMPORARILY_UNAVAILABLE, "다운로드 주소 없음")
        return DownloadTicket(file, MegaApi.secure(url, requireHttps))
    }

    private suspend fun request(link: MegaLink, mode: String): JsonObject {
        val body = buildJsonObject {
            put("link", link.id)
            put("m", mode)
        }
        val scheme = if (requireHttps) "https" else "http"
        val request = Request.Builder().url("$scheme://${link.service}/api")
            .header("User-Agent", HttpClients.USER_AGENT)
            .post(body.toString().toRequestBody(MegaApi.JSON_TYPE))
            .build()
        val text = try {
            client().execute(request, Dispatchers.IO) { _, response ->
                if (!response.isSuccessful) throw MegaException(ErrorCode.SERVER, "${link.service} HTTP ${response.code}")
                response.body.string()
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw MegaException(ErrorCode.NETWORK, e.toString(), cause = e)
        }
        val parsed = try {
            MegaApi.JSON.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw MegaException(ErrorCode.SERVER, "${link.service}: ${text.take(80)}", cause = e)
        }
        val reply = (if (parsed is JsonArray) parsed.firstOrNull() else parsed) as? JsonObject
            ?: throw MegaException(ErrorCode.LINK_NOT_FOUND, "${link.service}: ${text.take(80)}")
        reply.text("error")?.let { throw MegaException(ErrorCode.LINK_NOT_FOUND, "${link.service}: $it") }
        return reply
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
}
