package app.megadownloader.core.server

object MimeTypes {
    private val VIDEO = mapOf(
        "mp4" to "video/mp4", "m4v" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm",
        "avi" to "video/x-msvideo", "mov" to "video/quicktime", "wmv" to "video/x-ms-wmv", "flv" to "video/x-flv",
        "ts" to "video/mp2t", "m2ts" to "video/mp2t", "mpg" to "video/mpeg", "mpeg" to "video/mpeg",
        "3gp" to "video/3gpp", "ogv" to "video/ogg",
    )
    private val AUDIO = mapOf(
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "flac" to "audio/flac",
        "ogg" to "audio/ogg", "opus" to "audio/ogg", "wav" to "audio/x-wav", "wma" to "audio/x-ms-wma",
    )

    fun of(fileName: String): String {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return VIDEO[extension] ?: AUDIO[extension] ?: "application/octet-stream"
    }

    /** 받지 않고 바로 재생할 만한 파일인지. */
    fun isPlayable(fileName: String): Boolean {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return extension in VIDEO || extension in AUDIO
    }
}
