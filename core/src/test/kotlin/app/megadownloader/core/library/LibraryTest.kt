package app.megadownloader.core.library

import app.megadownloader.core.link.MegaLink
import app.megadownloader.core.link.MegaLink.Kind
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val FILE_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

class LibraryTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val file = MegaLink(Kind.FILE, "AbCd1234", FILE_KEY)
    private val folder = MegaLink(Kind.FOLDER, "FoLd9876", "AAECAwQFBgcICQoLDA0ODw")

    @Test
    fun `library written by the original program`() {
        // Link는 원본의 AES_EncryptString("{HIDDEN}https://mega.nz/#!AbCd1234!…", …) 결과다.
        val xml = """<?xml version="1.0"?><ExportedXML><Elements><Element><Name>영화 &amp; 자막</Name><Desc>설명</Desc>
            |<IMDB>tt0111161</IMDB><Link>XDErj80QEit87aKF1jaE3mJgdMBSn2MG+/+JFBhjTwaxs9gLhnYMogX+SCTCkckKnPD4HX41HcDyf0+SjpDRVrokRsUht3on8d2id86RB1s=</Link>
            |</Element><Element><Name>깨진 항목</Name><Link>AAAA</Link></Element></Elements></ExportedXML>
        """.trimMargin()
        assertTrue(LibraryFormat.isLibrary(xml))
        assertEquals(
            listOf(LibraryEntry(name = "영화 & 자막", link = file.copy(hidden = true), description = "설명", imdb = "tt0111161")),
            LibraryFormat.import("앞에 붙은 말 $xml 뒤에 붙은 말"),
        )
    }

    @Test
    fun `export and import`() {
        val entries = listOf(
            LibraryEntry(name = "가 <b>&\"나\"\u0001", link = file, description = "첫째\n둘째", comments = "c", poster = "p", filmaffinity = "f", allocine = "a"),
            LibraryEntry(name = "폴더", link = folder),
            LibraryEntry(name = "폴더 안", link = MegaLink(Kind.FOLDER_FILE, "FoLd9876", key = FILE_KEY, node = "NoDe5678")),
        )
        val expected = listOf(entries[0].copy(name = "가 <b>&\"나\"")) + entries.drop(1)
        assertEquals(expected, LibraryFormat.import(LibraryFormat.export(entries, plainText = true)))
        val packed = LibraryFormat.export(entries)
        assertTrue(packed.startsWith("{MEGALIBRARY}") && packed.endsWith("{:MEGALIBRARY}"))
        assertEquals(expected, LibraryFormat.import("받으세요: $packed"))
        assertEquals(expected, LibraryFormat.import(packed.replace("{:", "</").replace('{', '<').replace('}', '>')))
        assertTrue(LibraryFormat.import(LibraryFormat.export(entries, hideLinks = true)).all { it.link.hidden })
    }

    @Test
    fun `documents that try to read local files are refused`() {
        val secret = temporary.newFile("secret.txt").apply { writeText("secret") }
        val xml = """<ExportedXML><!DOCTYPE a [<!ENTITY x SYSTEM "file://$secret">]><Elements><Element><Name>&x;</Name></Element></Elements></ExportedXML>"""
        assertEquals(emptyList<LibraryEntry>(), LibraryFormat.import(xml))
        assertEquals(emptyList<LibraryEntry>(), LibraryFormat.import("<ExportedXML><Elements></ExportedXML>"))
        assertEquals(emptyList<LibraryEntry>(), LibraryFormat.import("{MEGALIBRARY}AAAA{:MEGALIBRARY}"))
        assertFalse(LibraryFormat.isLibrary("<Elements/>"))
    }

    @Test
    fun `store keeps names in order and links unique`() {
        val storage = File(temporary.root, "library.json")
        val library = Library(storage)
        assertEquals(2, library.add(listOf(LibraryEntry(name = "b", link = folder), LibraryEntry(name = "A", link = file))))
        assertEquals(0, library.add(listOf(LibraryEntry(name = "같은 링크", link = file))))
        assertEquals(listOf("A", "b"), library.entries.value.map { it.name })

        val first = library.entries.value.first()
        library.update(first.copy(name = "z", comments = "본 것"))
        assertEquals(listOf("b", "z"), Library(storage).entries.value.map { it.name })
        assertEquals("본 것", Library(storage).entries.value.last().comments)

        val reopened = Library(storage)
        reopened.remove(setOf(first.id))
        reopened.add(listOf(LibraryEntry(name = "다시", link = file)))
        val ids = reopened.entries.value.map { it.id }
        assertEquals("지운 번호를 다시 쓰지 않는다", ids.size, (ids - first.id).size)
    }
}
