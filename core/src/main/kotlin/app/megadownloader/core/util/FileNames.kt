package app.megadownloader.core.util

import java.text.Normalizer

/** 링크 제공자가 정한 이름을 안드로이드 저장소에서 안전하게 쓸 수 있도록 다듬는다. */
object FileNames {
    /** 파일 시스템 한도(255바이트)에서 `.part`와 ` (99)` 같은 꼬리표가 붙을 자리를 남긴 길이. */
    private const val MAX_BYTES = 240
    private const val MAX_EXTENSION_BYTES = 20

    private const val FORBIDDEN = "\\/:*?\"<>|"

    fun sanitize(name: String): String {
        // macOS에서 올린 파일은 한글이 자모로 풀려(NFD) 있어 그대로 두면 화면에 깨져 보인다.
        val normalized = Normalizer.normalize(name, Normalizer.Form.NFC)
        val cleaned = buildString(normalized.length) {
            for (c in normalized) append(if (c < ' ' || c == '\u007F' || c in FORBIDDEN) '_' else c)
        }.trim().trimEnd('.', ' ')
        // 여기까지 왔을 때 점만으로 된 이름("..")은 이미 빈 문자열이 되어 있다.
        if (cleaned.isEmpty()) return "_"
        return truncate(cleaned)
    }

    /** `/`로 구분된 상대 경로의 각 단계를 [sanitize]한다. */
    fun sanitizePath(path: String): String =
        path.split('/', '\\').filter { it.isNotBlank() && it != "." }.joinToString("/") { sanitize(it) }

    /** [taken]이면 `이름 (2).확장자`처럼 번호를 붙여 비어 있는 이름을 찾는다. */
    fun unique(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val (base, extension) = split(name)
        var number = 2
        while (true) {
            val candidate = "$base ($number)$extension"
            if (!taken(candidate)) return candidate
            number++
        }
    }

    /** 이름과 점을 포함한 확장자로 나눈다. */
    fun split(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) name to "" else name.substring(0, dot) to name.substring(dot)
    }

    /** `.tar.gz`까지 포함한 확장자와 `.part1`, `.001` 같은 분할 표시를 뗀, 묶음 이름으로 쓸 만한 부분. */
    fun titleOf(fileName: String): String {
        var title = split(fileName).first
        if (fileName.matches(NUMBERED_VOLUME)) title = split(title).first
        return title.replace(INNER_SUFFIX, "").ifBlank { fileName }
    }

    private val NUMBERED_VOLUME = Regex(".+\\.[0-9]{3}$")
    private val INNER_SUFFIX = Regex("\\.(?:part[0-9]+|tar)$", RegexOption.IGNORE_CASE)

    private fun truncate(name: String): String {
        if (name.utf8Size() <= MAX_BYTES) return name
        val (base, extension) = split(name).let { if (it.second.utf8Size() > MAX_EXTENSION_BYTES) name to "" else it }
        val limit = MAX_BYTES - extension.utf8Size()
        val kept = StringBuilder()
        var bytes = 0
        var index = 0
        while (index < base.length) {
            val codePoint = base.codePointAt(index)
            val chars = Character.toChars(codePoint)
            val size = String(chars).utf8Size()
            if (bytes + size > limit) break
            kept.append(chars)
            bytes += size
            index += chars.size
        }
        return kept.toString().trimEnd('.', ' ') + extension
    }

    private fun String.utf8Size(): Int = toByteArray(Charsets.UTF_8).size
}
