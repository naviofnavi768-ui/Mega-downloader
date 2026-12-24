package app.megadownloader.core.link

import app.megadownloader.core.link.MegaLink.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ID = "AbCd1234"
private const val FILE_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
private const val FOLDER_KEY = "AAECAwQFBgcICQoLDA0ODw"
private const val NODE = "NoDe5678"

class LinkParserTest {
    private val file = MegaLink(Kind.FILE, ID, FILE_KEY)
    private val folder = MegaLink(Kind.FOLDER, ID, FOLDER_KEY)

    @Test
    fun `every notation of a file link`() {
        for (text in listOf(
            "https://mega.nz/file/$ID#$FILE_KEY",
            "http://www.mega.nz/file/$ID#$FILE_KEY",
            "mega.nz/file/$ID#$FILE_KEY",
            "https://mega.co.nz/#!$ID!$FILE_KEY",
            "https://mega.nz/#!$ID!$FILE_KEY",
            "https://mega.nz/#%21$ID%21$FILE_KEY",
            "https://mega.nz/file/$ID%23$FILE_KEY",
            "https://mega.nz/embed/$ID#$FILE_KEY",
            "https://mega.nz/embed#!$ID!$FILE_KEY",
            "mega://#!$ID!$FILE_KEY",
            "mega:///#!$ID!$FILE_KEY",
            "mega:!$ID!$FILE_KEY",
            "mega://file/$ID#$FILE_KEY",
            "mega:#file/$ID#$FILE_KEY",
            "chrome://mega/content/secure.html#!$ID!$FILE_KEY",
            "http://megashur.se/out.php?m=$ID!$FILE_KEY",
        )) {
            assertEquals(text, file, LinkParser.parseOne(text))
        }
    }

    @Test
    fun `folder links and their children`() {
        assertEquals(folder, LinkParser.parseOne("https://mega.nz/folder/$ID#$FOLDER_KEY"))
        assertEquals(folder, LinkParser.parseOne("https://mega.co.nz/#F!$ID!$FOLDER_KEY"))
        assertEquals(folder, LinkParser.parseOne("mega://F!$ID!$FOLDER_KEY"))
        assertEquals(folder.copy(node = NODE), LinkParser.parseOne("https://mega.nz/folder/$ID#$FOLDER_KEY/folder/$NODE"))
        assertEquals(folder.copy(node = NODE), LinkParser.parseOne("https://mega.nz/#F!$ID!$FOLDER_KEY!$NODE"))
        val inside = MegaLink(Kind.FOLDER_FILE, ID, node = NODE, folderKey = FOLDER_KEY)
        assertEquals(inside, LinkParser.parseOne("https://mega.nz/folder/$ID#$FOLDER_KEY/file/$NODE"))
        assertEquals(inside, LinkParser.parseOne("https://mega.nz/#F!$ID!$FOLDER_KEY?$NODE"))
    }

    @Test
    fun `in-folder file notation of the original program`() {
        val expected = MegaLink(Kind.FOLDER_FILE, ID, key = FILE_KEY, node = NODE)
        assertEquals(expected, LinkParser.parseOne("http://mega.co.nz/#N!$NODE!$FILE_KEY=###n=$ID"))
        assertEquals(expected, LinkParser.parseOne(expected.toUrl()))
        // 원본의 URLExtractor.GenerateEncodedURILink로 만든 값
        assertEquals(
            expected,
            LinkParser.parseOne("mega://enc2?Ut1UUJa6pplCvjKB4bheMJx1tssjX5OsbAZhkIjhAMHCTwIbvRnvwQqT3va6YsZmWrRFUjrezA7WKG19tNLKEyT5C7-BXdjfBe6ybTijThQ"),
        )
    }

    @Test
    fun `decodes enc links made by the original program`() {
        val enc = "mega://enc?VNcjSQCH6ynR2LoTJ8FsckPJR64vFHh6y3sFdgjpRqutOsRYM3KIP8ZwTdOX8nWjW5UsgHCH9y0o2rWjoejGWQ"
        val enc2 = "mega://enc2?VBDXKYkh-C_qUCOBiLl7DtdWpLmULhs-NDJ1JCH_jCTgynN_tEc7eKWyxE3elDLhspEA_nbS5-3JWCXsl30g5w"
        val fenc2 = "mega://fenc2?VBDXKYkh-C_qUCOBiLl7Dhk00Dx1hZg3sKqlyIzXqzdPyv-rRtKYTXlEbfpafjvI"
        assertEquals(file, LinkParser.parseOne(enc))
        assertEquals(file, LinkParser.parseOne(enc2))
        assertEquals(file, LinkParser.parseOne(enc2.replace("enc2?", "enc2/?")))
        assertEquals(folder, LinkParser.parseOne(fenc2))
        // 만드는 쪽도 원본과 바이트 단위로 같아야 원본에서 열린다.
        assertEquals(enc2, LinkCodec.encode(file))
        assertEquals(fenc2, LinkCodec.encode(folder))
    }

    @Test
    fun `cuts links that touch Korean text`() {
        val text = "링크는 https://mega.nz/file/$ID#${FILE_KEY}입니다. 폴더는(https://mega.nz/folder/$ID#$FOLDER_KEY)에서 받으세요"
        assertEquals(listOf(ParsedLink.Mega(file), ParsedLink.Mega(folder)), LinkParser.extract(text))
    }

    @Test
    fun `ignores invisible characters`() {
        assertEquals(file, LinkParser.parseOne("https://mega.nz/file/$ID\u200B#\u200B$FILE_KEY\uFEFF"))
    }

    @Test
    fun `keeps the order and drops duplicates`() {
        val other = "ZzZz9999"
        val text = "mega://#!$other!$FILE_KEY\nhttps://mega.nz/file/$ID#$FILE_KEY\nhttps://mega.nz/#!$ID!$FILE_KEY"
        assertEquals(
            listOf(other, ID),
            LinkParser.extract(text).map { (it as ParsedLink.Mega).link.id },
        )
    }

    @Test
    fun `tells missing and truncated keys apart`() {
        val missing = LinkParser.parseOne("https://mega.nz/file/$ID")
        assertEquals(MegaLink(Kind.FILE, ID), missing)
        assertFalse(missing!!.hasUsableKey)
        assertFalse(LinkParser.parseOne("https://mega.nz/file/$ID#${FILE_KEY.take(30)}")!!.hasUsableKey)
        assertTrue(file.hasUsableKey)
        assertTrue(folder.hasUsableKey)
    }

    @Test
    fun `special link kinds`() {
        assertEquals(listOf(ParsedLink.Elc("uWAAAAAm")), LinkParser.extract("mega://elc?uWAAAAAm"))
        assertEquals(listOf(ParsedLink.Protected("AgHwRk")), LinkParser.extract("https://mega.nz/#P!AgHwRk"))
        assertEquals(
            MegaLink(Kind.CRYPTER, "!abc.def!0f9e", service = "megacrypter.com"),
            LinkParser.parseOne("http://megacrypter.com/!abc.def!0f9e"),
        )
        assertNull(LinkParser.parseOne("https://example.com/file/$ID#$FILE_KEY"))
        assertTrue(LinkParser.extract("링크 없음").isEmpty())
    }

    @Test
    fun `links survive a round trip`() {
        for (link in listOf(
            file, folder, folder.copy(node = NODE),
            MegaLink(Kind.FOLDER_FILE, ID, node = NODE, folderKey = FOLDER_KEY),
            MegaLink(Kind.CRYPTER, "!abc!0f9e", service = "youpaste.co"),
        )) {
            assertEquals(link, LinkParser.parseOne(link.toUrl()))
        }
        val mixed = listOf(ParsedLink.Mega(file), ParsedLink.Elc("AbC-_9"), ParsedLink.Protected("AgHwRk"))
        assertEquals(mixed, LinkParser.extract(mixed.joinToString("\n") { it.toText() }))
    }
}
