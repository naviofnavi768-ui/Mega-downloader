package app.megadownloader.core.link

import app.megadownloader.core.api.HttpClients
import app.megadownloader.core.api.execute
import app.megadownloader.core.settings.ElcAccount
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

class ContainerException(val reason: Reason, detail: String? = null, cause: Throwable? = null) :
    Exception(detail ?: reason.name, cause) {
    enum class Reason {
        /** 잘렸거나 다른 형식이다. */
        MALFORMED,

        /** 열려면 [message]에 적힌 서버의 계정이 있어야 한다. */
        ACCOUNT_REQUIRED,

        /** 서버가 거절했다. 이유가 [message]에 있다. */
        REFUSED,
        NETWORK,
    }
}

/** 외부 서버의 도움을 받아야 열 수 있는 링크 컨테이너(ELC, DLC)를 다룬다. */
class ContainerClient(
    private val client: () -> OkHttpClient,
    private val dlcService: String = "https://dcrypt.it/decrypt/paste",
    /** 계정 정보를 평문으로 보내지 않도록 HTTPS만 쓴다. 테스트에서만 끈다. */
    private val requireHttps: Boolean = true,
) {
    suspend fun openElc(payload: String, accounts: List<ElcAccount>): List<MegaLink> {
        val container = ElcContainer.parse(payload) ?: throw ContainerException(ContainerException.Reason.MALFORMED)
        val key = if (container.needsServer) {
            val account = accounts.firstOrNull { it.url.trim().equals(container.server.trim(), ignoreCase = true) }
                ?: throw ContainerException(ContainerException.Reason.ACCOUNT_REQUIRED, container.server)
            convertKey(account, "D", container.lockedKey)
        } else {
            null
        }
        return container.open(key) ?: throw ContainerException(ContainerException.Reason.MALFORMED)
    }

    /** @param account 비워 두면 누구나 열 수 있는 컨테이너가 된다. */
    suspend fun createElc(links: List<MegaLink>, account: ElcAccount?): String =
        if (account == null) ElcContainer.create(links) else ElcContainer.create(links, account.url) { convertKey(account, "E", it) }

    /**
     * JDownloader의 `.dlc` 파일 내용을 푼다.
     *
     * 이 형식은 키가 공개되어 있지 않아 원본과 마찬가지로 외부 서비스에 내용을 보내 해독한다.
     */
    suspend fun openDlc(content: String): List<ParsedLink> {
        val text = content.trim()
        if (text.length < MIN_DLC_LENGTH || !DLC_ALPHABET.matches(text)) {
            throw ContainerException(ContainerException.Reason.MALFORMED)
        }
        val reply = post(dlcService, FormBody.Builder().add("content", text).build())
        // JSON 문자열 안의 주소는 `\/`로 적혀 있다.
        val links = LinkParser.extract(reply.replace("\\/", "/"))
        if (links.isEmpty()) throw ContainerException(ContainerException.Reason.REFUSED, reply.take(MAX_DETAIL))
        return links
    }

    /** 서버에서 키를 잠그거나("E") 푼다("D"). */
    private suspend fun convertKey(account: ElcAccount, operation: String, data: String): String {
        val form = FormBody.Builder()
            .add("OPERATION_TYPE", operation)
            .add("DATA", data)
            .add("USER", account.user)
            .add("APIKEY", account.apiKey)
            .build()
        val url = if (requireHttps) account.url.trim().replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://") else account.url
        val text = post(url, form)
        val reply = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: throw ContainerException(ContainerException.Reason.REFUSED, text.take(MAX_DETAIL))
        reply.text("e")?.let { throw ContainerException(ContainerException.Reason.REFUSED, it) }
        return reply.text("d") ?: throw ContainerException(ContainerException.Reason.REFUSED)
    }

    private suspend fun post(url: String, form: FormBody): String {
        val request = try {
            Request.Builder().url(url).header("User-Agent", HttpClients.USER_AGENT).post(form).build()
        } catch (e: IllegalArgumentException) {
            throw ContainerException(ContainerException.Reason.REFUSED, e.message, e)
        }
        return try {
            client().execute(request, Dispatchers.IO) { _, response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                response.body.string()
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw ContainerException(ContainerException.Reason.NETWORK, e.message, e)
        }
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull?.ifEmpty { null }

    private companion object {
        const val MIN_DLC_LENGTH = 100
        const val MAX_DETAIL = 200
        val DLC_ALPHABET = Regex("[A-Za-z0-9+/=\\s]+")
    }
}
