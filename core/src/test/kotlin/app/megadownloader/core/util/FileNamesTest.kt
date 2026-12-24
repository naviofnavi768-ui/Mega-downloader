package app.megadownloader.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {
    @Test
    fun `replaces characters that cannot be stored`() {
        assertEquals("a_b_c_.txt", FileNames.sanitize("a/b:c?.txt"))
        assertEquals("_", FileNames.sanitize(".."))
        assertEquals("_", FileNames.sanitize("   "))
        assertEquals("줄_바꿈.zip", FileNames.sanitize(" 줄\n바꿈.zip. "))
        assertEquals("_etc/passwd", FileNames.sanitizePath("../_etc/./passwd").removePrefix("_/"))
    }

    @Test
    fun `cannot escape to a parent folder`() {
        assertEquals("_/_/a", FileNames.sanitizePath("../..//a"))
        assertEquals("C_/x", FileNames.sanitizePath("C:\\x"))
    }

    @Test
    fun `composes decomposed Hangul`() {
        assertEquals("한글.txt", FileNames.sanitize("\u1112\u1161\u11AB\u1100\u1173\u11AF.txt"))
    }

    @Test
    fun `shortens long Hangul names but keeps the extension`() {
        val result = FileNames.sanitize("가".repeat(200) + ".part1.rar")
        assertTrue(result.toByteArray().size <= 240)
        assertTrue(result.endsWith(".rar"))
        val emoji = FileNames.sanitize("🎬".repeat(100))
        assertEquals(240, emoji.toByteArray().size)
        assertTrue(emoji.codePoints().allMatch { it == "🎬".codePointAt(0) })
    }

    @Test
    fun `adds a number when a name is taken`() {
        val taken = setOf("a.zip", "a (2).zip")
        assertEquals("a (3).zip", FileNames.unique("a.zip") { it in taken })
        assertEquals("b", FileNames.unique("b") { it in taken })
    }

    @Test
    fun `derives a package title`() {
        assertEquals("영화", FileNames.titleOf("영화.part01.rar"))
        assertEquals("backup", FileNames.titleOf("backup.7z.001"))
        assertEquals("backup", FileNames.titleOf("backup.tar.gz"))
        assertEquals("문서", FileNames.titleOf("문서.pdf"))
        assertEquals(".bashrc", FileNames.titleOf(".bashrc"))
    }
}
