package app.megadownloader.core.api

/** 사용자에게 알려야 하는 실패 원인. 표시 문구는 앱이 언어에 맞게 고른다. */
enum class ErrorCode(
    /** 시간이 지나면 저절로 풀릴 수 있어 자동 재시도할 가치가 있는지. */
    val transient: Boolean,
) {
    NETWORK(true),
    QUOTA_EXCEEDED(true),
    RATE_LIMITED(true),
    TEMPORARILY_UNAVAILABLE(true),
    SERVER(true),
    LINK_NOT_FOUND(false),
    LINK_BLOCKED(false),
    FOLDER_EMPTY(false),
    ACCESS_DENIED(false),
    KEY_MISSING(false),
    KEY_INVALID(false),
    STORAGE_FULL(false),
    STORAGE_ERROR(false),
    INTEGRITY(false),
    UNSUPPORTED(false),
    UNKNOWN(true),
}

open class MegaException(
    val code: ErrorCode,
    /** 로그와 오류 상세에 남길 기술 정보. */
    val detail: String? = null,
    /** 서버가 알려 준, 다시 시도할 수 있을 때까지의 시간(초). */
    val retryAfterSeconds: Long? = null,
    cause: Throwable? = null,
) : Exception(detail ?: code.name, cause) {
    companion object {
        /** API가 돌려주는 음수 오류 번호를 해석한다. */
        fun fromApi(number: Int): MegaException {
            val code = when (number) {
                -2, -9, -10, -13 -> ErrorCode.LINK_NOT_FOUND
                -4 -> ErrorCode.RATE_LIMITED
                -6, -16 -> ErrorCode.LINK_BLOCKED
                -8, -11 -> ErrorCode.ACCESS_DENIED
                -14 -> ErrorCode.KEY_INVALID
                -17, -24 -> ErrorCode.QUOTA_EXCEEDED
                -3, -18, -19 -> ErrorCode.TEMPORARILY_UNAVAILABLE
                else -> ErrorCode.SERVER
            }
            return MegaException(code, "MEGA API $number")
        }
    }
}
