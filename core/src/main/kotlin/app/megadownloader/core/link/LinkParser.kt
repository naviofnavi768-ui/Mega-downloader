package app.megadownloader.core.link

import app.megadownloader.core.link.MegaLink.Kind

/**
 * 임의의 텍스트에서 MEGA 링크를 찾는다.
 *
 * 안드로이드 정규식의 `\w`, `\d`, `\b`는 한글까지 포함하므로 여기서는 쓰지 않는다.
 * 그래야 "…#키입니다"처럼 조사에 바로 붙은 링크도 정확히 잘린다.
 */
object LinkParser {
    private const val C = "[A-Za-z0-9_-]"
    private const val HANDLE = "$C{8}"
    private const val SITE = "(?:https?://)?(?:www\\.)?mega(?:\\.co)?\\.(?:nz|app)/"
    private const val SCHEME = "mega:/{0,3}"

    /** `mega.nz/file/ID#KEY`, `mega.nz/folder/ID#KEY/file/HANDLE`, `mega://file/ID#KEY` */
    private val PATH_STYLE = Regex(
        "(?:$SITE(?:[a-z]{2}(?:[_-][a-z]{2})?/)?|$SCHEME#?)(file|folder|embed)/($HANDLE)" +
            "(?:#($C+))?(?:/(file|folder)/($HANDLE))?",
        RegexOption.IGNORE_CASE,
    )

    /**
     * `mega.nz/#!ID!KEY`, `mega.nz/#F!ID!KEY!SUBFOLDER`, `mega.nz/#F!ID!KEY?FILE`, `mega://#!ID!KEY`,
     * 그리고 원본 MegaDownloader가 폴더 안의 파일에 쓰던 `#N!HANDLE!KEY=###n=FOLDER`
     */
    private val HASH_STYLE = Regex(
        "(?:$SITE(?:embed)?#|chrome://mega/content/secure\\.html#|$SCHEME#?)([FN])?!(?:N\\?)?($HANDLE)" +
            "(?:!($C+)(?:=###n=($HANDLE)|([!?])($HANDLE))?)?",
        RegexOption.IGNORE_CASE,
    )

    private val MEGASHUR = Regex(
        "(?:https?://)?(?:www\\.)?megashur\\.se/out\\.php\\?m=($HANDLE)!($C+)",
        RegexOption.IGNORE_CASE,
    )
    private val ENCODED = Regex("$SCHEME(f?enc2?)/?\\?($C+)", RegexOption.IGNORE_CASE)
    private val ELC = Regex("${SCHEME}elc/?\\?($C+)", RegexOption.IGNORE_CASE)
    private val PROTECTED = Regex("(?:$SITE#|$SCHEME#?)P!($C+)", RegexOption.IGNORE_CASE)
    private val CRYPTER = Regex(
        "(?:https?://)?(?:www\\.)?(megacrypter\\.com|youpaste\\.co|linkcrypter\\.net|encrypterme\\.ga)" +
            "/(![^!\\s\"'<>]+!$C+)",
        RegexOption.IGNORE_CASE,
    )

    private val INVISIBLE = Regex("[\\u00AD\\u200B-\\u200D\\u2060\\uFEFF]")

    /** 등장 순서대로, 중복 없이 돌려준다. */
    fun extract(text: String): List<ParsedLink> {
        if (text.isEmpty()) return emptyList()
        val clean = normalize(text)
        val found = ArrayList<Pair<Int, ParsedLink>>()

        fun collect(regex: Regex, build: (MatchResult) -> ParsedLink?) {
            regex.findAll(clean).forEach { match ->
                build(match)?.let { found += match.range.first to it }
            }
        }

        collect(PATH_STYLE) { m ->
            val folder = m.groupValues[1].equals("folder", ignoreCase = true)
            val subType = m.text(4)
            val sub = m.text(5)
            ParsedLink.Mega(
                when {
                    !folder -> file(m.groupValues[2], m.text(3))
                    subType.equals("file", ignoreCase = true) -> folderFile(m.groupValues[2], m.text(3), sub)
                    else -> folder(m.groupValues[2], m.text(3), sub)
                },
            )
        }
        collect(HASH_STYLE) { m ->
            val handle = m.groupValues[2]
            val key = m.text(3)
            val parentFolder = m.text(4)
            ParsedLink.Mega(
                when {
                    parentFolder != null ->
                        MegaLink(Kind.FOLDER_FILE, id = parentFolder, node = handle, key = key.trimTo(FILE_KEY_LENGTH))
                    m.text(1).equals("N", ignoreCase = true) -> return@collect null
                    m.text(1).equals("F", ignoreCase = true) ->
                        if (m.text(5) == "?") folderFile(handle, key, m.text(6)) else folder(handle, key, m.text(6))
                    else -> file(handle, key)
                },
            )
        }
        collect(MEGASHUR) { m -> ParsedLink.Mega(file(m.groupValues[1], m.groupValues[2])) }
        collect(ENCODED) { m -> LinkCodec.decode(m.groupValues[1], m.groupValues[2])?.let(ParsedLink::Mega) }
        collect(ELC) { m -> ParsedLink.Elc(m.groupValues[1]) }
        collect(PROTECTED) { m -> ParsedLink.Protected(m.groupValues[1]) }
        collect(CRYPTER) { m ->
            ParsedLink.Mega(MegaLink(Kind.CRYPTER, id = m.groupValues[2], service = m.groupValues[1].lowercase()))
        }

        return found.sortedBy { it.first }
            .map { it.second }
            .distinctBy { (it as? ParsedLink.Mega)?.link?.identity ?: it }
    }

    /** 링크 하나만 담긴 텍스트를 해석한다. */
    fun parseOne(text: String): MegaLink? =
        (extract(text).firstOrNull() as? ParsedLink.Mega)?.link

    fun containsLink(text: String): Boolean = extract(text).isNotEmpty()

    /** 메신저나 문서 편집기를 거치며 섞이는 보이지 않는 문자와 퍼센트 인코딩을 정리한다. */
    private fun normalize(text: String): String = text
        .replace(INVISIBLE, "")
        .replace("%21", "!")
        .replace("%23", "#")
        .replace("%20", "")

    private fun file(id: String, key: String?) =
        MegaLink(Kind.FILE, id = id, key = key.trimTo(FILE_KEY_LENGTH))

    private fun folder(id: String, key: String?, sub: String?) =
        MegaLink(Kind.FOLDER, id = id, key = key.trimTo(FOLDER_KEY_LENGTH), node = sub)

    private fun folderFile(id: String, key: String?, node: String?) =
        MegaLink(Kind.FOLDER_FILE, id = id, folderKey = key.trimTo(FOLDER_KEY_LENGTH), node = node)

    private fun MatchResult.text(group: Int): String? = groupValues[group].ifEmpty { null }

    /** 키 뒤에 영문·숫자가 바로 붙어 있어도 키 길이까지만 쓴다. */
    private fun String?.trimTo(length: Int): String? = this?.take(length)

    private const val FILE_KEY_LENGTH = 43
    private const val FOLDER_KEY_LENGTH = 22
}
