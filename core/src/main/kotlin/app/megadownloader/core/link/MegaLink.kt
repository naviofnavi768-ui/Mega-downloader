package app.megadownloader.core.link

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.crypto.FileKey
import kotlinx.serialization.Serializable

/** 내려받을 수 있는 대상 하나를 가리키는 링크. */
@Serializable
data class MegaLink(
    val kind: Kind,
    /** 파일/폴더의 공개 핸들. [Kind.CRYPTER]에서는 서비스가 발급한 `!a!b` 형태의 토큰. */
    val id: String,
    /** 파일 키(32바이트) 또는 폴더 키(16바이트)의 Base64. */
    val key: String? = null,
    /** 폴더 안의 파일 핸들([Kind.FOLDER_FILE]) 또는 하위 폴더 핸들([Kind.FOLDER]). */
    val node: String? = null,
    /** [Kind.FOLDER_FILE]에서 공개 링크를 다시 만들 때 쓰는 폴더 키. */
    val folderKey: String? = null,
    /** [Kind.CRYPTER]의 서비스 호스트. */
    val service: String? = null,
    /** ELC처럼 주소를 보여 주지 않기로 한 출처에서 온 링크. */
    val hidden: Boolean = false,
) {
    enum class Kind { FILE, FOLDER, FOLDER_FILE, CRYPTER }

    /** 같은 대상을 가리키는지 비교할 때 쓰는 값. */
    val identity: String
        get() = when (kind) {
            Kind.FILE -> "file:$id"
            Kind.FOLDER -> "folder:$id/${node.orEmpty()}"
            Kind.FOLDER_FILE -> "node:$id/$node"
            Kind.CRYPTER -> "crypter:$service/$id"
        }

    /** 다운로드에 필요한 키가 온전히 들어 있는지. */
    val hasUsableKey: Boolean
        get() = when (kind) {
            Kind.FILE -> FileKey.parse(key) != null
            Kind.FOLDER -> key.isFolderKey()
            Kind.FOLDER_FILE -> FileKey.parse(key) != null || folderKey.isFolderKey()
            Kind.CRYPTER -> true
        }

    /** 현재 MEGA가 쓰는 공개 주소 형식. */
    fun toUrl(): String = when (kind) {
        Kind.FILE -> "https://mega.nz/file/$id" + key.fragment()
        Kind.FOLDER -> "https://mega.nz/folder/$id" + key.fragment() + (node?.let { "/folder/$it" } ?: "")
        // 폴더 키를 모르면 원본 MegaDownloader의 #N! 형식으로 남겨 다시 가져올 수 있게 한다.
        Kind.FOLDER_FILE -> if (folderKey != null) {
            "https://mega.nz/folder/$id#$folderKey/file/$node"
        } else {
            "https://mega.nz/#N!$node!${key.orEmpty()}=###n=$id"
        }
        Kind.CRYPTER -> "https://$service/$id"
    }

    private fun String?.fragment() = if (isNullOrEmpty()) "" else "#$this"
    private fun String?.isFolderKey() = this != null && Base64Url.decode(this).size == FOLDER_KEY_SIZE

    companion object {
        const val FOLDER_KEY_SIZE = 16
    }
}

/** 텍스트에서 찾아낸 항목. 바로 받을 수 있는 링크와 한 번 더 풀어야 하는 링크를 구분한다. */
sealed interface ParsedLink {
    /** [LinkParser]가 다시 알아볼 수 있는 글. */
    fun toText(): String

    data class Mega(val link: MegaLink) : ParsedLink {
        override fun toText() = link.toUrl()
    }

    /** 여러 링크를 담은 `mega://elc?` 컨테이너. */
    data class Elc(val payload: String) : ParsedLink {
        override fun toText() = "mega://elc?$payload"
    }

    /** 비밀번호로 보호된 공식 링크(`mega.nz/#P!...`). */
    data class Protected(val payload: String) : ParsedLink {
        override fun toText() = "https://mega.nz/#P!$payload"
    }
}
