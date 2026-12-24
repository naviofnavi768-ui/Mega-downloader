package app.megadownloader.core.library

import app.megadownloader.core.crypto.Base64Url
import app.megadownloader.core.link.LinkCodec
import app.megadownloader.core.link.LinkParser
import app.megadownloader.core.link.MegaLink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException

/** 원본 MegaDownloader의 스트리밍 보관함과 주고받는 형식. */
object LibraryFormat {
    /** 원본에 내장된 고정 암호. 비밀 보호가 아니라 형식의 일부다. */
    private const val PASSWORD = "ae7}Kazdje/twiev"
    private const val HIDDEN = "{HIDDEN}"
    private const val MAX_SIZE = 32 * 1024 * 1024

    private val PLAIN = Regex("<ExportedXML>.*?</ExportedXML>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val PACKED = Regex("[<{]MEGALIBRARY[>}](.*?)[<{][/:]MEGALIBRARY[>}]", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** @param hideLinks 받는 사람에게 주소를 보여 주지 않도록 표시한다. */
    fun export(entries: List<LibraryEntry>, hideLinks: Boolean = false, plainText: Boolean = false): String {
        val xml = buildString {
            append("<ExportedXML><Elements>")
            for (entry in entries) {
                append("<Element>")
                field("Name", entry.name)
                field("Desc", entry.description)
                field("Com", entry.comments)
                field("Post", entry.poster)
                field("IMDB", entry.imdb)
                field("Filmaffinity", entry.filmaffinity)
                field("Allocine", entry.allocine)
                val link = (if (hideLinks || entry.link.hidden) HIDDEN else "") + entry.link.toOriginalUrl()
                field("Link", Base64.getEncoder().encodeToString(LinkCodec.encryptText(link, PASSWORD)))
                append("</Element>")
            }
            append("</Elements></ExportedXML>")
        }
        return if (plainText) xml else "{MEGALIBRARY}" + Base64Url.encode(gzip(xml)) + "{:MEGALIBRARY}"
    }

    /** 텍스트에 든 보관함 자료를 읽는다. 형식이 아니면 빈 목록. */
    fun import(text: String): List<LibraryEntry> {
        val documents = PLAIN.findAll(text).map { it.value } +
            PACKED.findAll(text).mapNotNull { gunzip(Base64Url.decode(it.groupValues[1])) }
        return documents.flatMap { read(it) }.toList()
    }

    fun isLibrary(text: String): Boolean = PLAIN.containsMatchIn(text) || PACKED.containsMatchIn(text)

    private fun read(xml: String): List<LibraryEntry> {
        // 외부 개체로 기기 안의 파일을 읽어 가는 수법을 막는다. 정상 자료에는 DTD가 없다.
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) return emptyList()
        val document = try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .apply { setErrorHandler(null) }
                .parse(InputSource(StringReader(xml)))
        } catch (_: SAXException) {
            return emptyList()
        } catch (_: IOException) {
            return emptyList()
        }
        val elements = document.getElementsByTagName("Element")
        return (0 until elements.length).mapNotNull { index ->
            val element = elements.item(index) as? Element ?: return@mapNotNull null
            val plain = decryptLink(element.text("Link")) ?: return@mapNotNull null
            val link = LinkParser.parseOne(plain.replace(HIDDEN, "")) ?: return@mapNotNull null
            LibraryEntry(
                name = element.text("Name").ifBlank { link.id },
                link = link.copy(hidden = HIDDEN in plain),
                description = element.text("Desc"),
                comments = element.text("Com"),
                poster = element.text("Post"),
                imdb = element.text("IMDB"),
                filmaffinity = element.text("Filmaffinity"),
                allocine = element.text("Allocine"),
            )
        }
    }

    private fun decryptLink(text: String): String? = LinkCodec.decryptText(Base64Url.decode(text), PASSWORD)

    /** 원본이 알아보는 옛 주소 형식. */
    private fun MegaLink.toOriginalUrl(): String = when {
        kind == MegaLink.Kind.FILE -> "https://mega.nz/#!$id!${key.orEmpty()}"
        kind == MegaLink.Kind.FOLDER && node == null -> "https://mega.nz/#F!$id!${key.orEmpty()}"
        kind == MegaLink.Kind.FOLDER_FILE && key != null -> "https://mega.nz/#N!$node!$key=###n=$id"
        else -> toUrl()
    }

    private fun StringBuilder.field(name: String, value: String) {
        if (value.isEmpty()) return
        append('<').append(name).append('>')
        for (c in value) {
            when {
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '>' -> append("&gt;")
                // XML 1.0에 적을 수 없는 제어 문자는 버린다.
                c < ' ' && c != '\t' && c != '\n' && c != '\r' -> Unit
                else -> append(c)
            }
        }
        append("</").append(name).append('>')
    }

    private fun Element.text(name: String): String {
        var child: Node? = firstChild
        while (child != null) {
            if (child.nodeName == name) return child.textContent.orEmpty().trim()
            child = child.nextSibling
        }
        return ""
    }

    private fun gzip(text: String): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) } }.toByteArray()

    private fun gunzip(data: ByteArray): String? = try {
        GZIPInputStream(data.inputStream()).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_SIZE) return null
            }
            out.toString("UTF-8").removePrefix("\uFEFF")
        }
    } catch (_: IOException) {
        null
    }
}
