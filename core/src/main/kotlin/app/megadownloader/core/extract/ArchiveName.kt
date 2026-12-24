package app.megadownloader.core.extract

/** 파일 이름에서 알아낸 압축 종류와 분할 순서. [key]가 같은 파일들은 한 묶음이다. */
data class ArchiveName(val type: Type, val key: String, val volume: Int) {
    enum class Type { ZIP, RAR, SEVEN_ZIP, TAR }

    companion object {
        /** [suffix]는 같은 벌의 파일들을 묶는 키를 만들 때 붙인다. 나뉘는 일이 없는 형식이면 null이고, 파일마다 따로 푼다. */
        private class Rule(pattern: String, val type: Type, val suffix: String?, val volume: (MatchResult) -> Int) {
            val regex = Regex(pattern, RegexOption.IGNORE_CASE)
        }

        private val RULES = listOf(
            Rule("^(.+)\\.part([0-9]{1,5})\\.rar$", Type.RAR, ".part.rar") { it.groupValues[2].toInt() },
            Rule("^(.+)\\.rar$", Type.RAR, ".rar") { 0 },
            // .r00 ~ .r99 다음은 .s00이다. .z는 분할 zip이 쓴다.
            Rule("^(.+)\\.([r-y])([0-9]{2})$", Type.RAR, ".rar") {
                (it.groupValues[2].lowercase()[0] - 'r') * 100 + it.groupValues[3].toInt() + 1
            },
            Rule("^(.+)\\.zip$", Type.ZIP, ".zip") { 0 },
            Rule("^(.+)\\.z([0-9]{2})$", Type.ZIP, ".zip") { it.groupValues[2].toInt() },
            Rule("^(.+)\\.zip\\.([0-9]{3})$", Type.ZIP, ".zip.") { it.groupValues[2].toInt() },
            Rule("^(.+)\\.7z$", Type.SEVEN_ZIP, ".7z") { 0 },
            Rule("^(.+)\\.7z\\.([0-9]{3})$", Type.SEVEN_ZIP, ".7z.") { it.groupValues[2].toInt() },
            Rule("^(.+)\\.(?:tar|tar\\.gz|tgz|tar\\.bz2|tbz2?|tar\\.xz|txz)$", Type.TAR, null) { 0 },
        )

        /** 풀 수 있는 압축 파일의 이름이 아니면 null. */
        fun of(fileName: String): ArchiveName? {
            for (rule in RULES) {
                val match = rule.regex.find(fileName) ?: continue
                val key = if (rule.suffix == null) fileName else match.groupValues[1] + rule.suffix
                return ArchiveName(rule.type, key.lowercase(), rule.volume(match))
            }
            return null
        }

        /** 압축을 풀어 넣을 폴더 이름. */
        fun titleOf(fileName: String): String {
            val match = RULES.firstNotNullOfOrNull { it.regex.find(fileName) }
            return match?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: fileName
        }
    }
}
