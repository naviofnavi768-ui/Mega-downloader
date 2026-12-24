package app.megadownloader

import android.app.Application
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import app.megadownloader.platform.Storage
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StorageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val storage = Storage(app)
    private val internal: File = Environment.getExternalStorageDirectory()

    private fun tree(id: String, authority: String = "com.android.externalstorage.documents"): Uri =
        DocumentsContract.buildTreeDocumentUri(authority, id)

    @Test
    fun `turns a picked folder into a path`() {
        assertEquals(File(internal, "Download/영화"), storage.directoryOf(tree("primary:Download/영화")))
        assertEquals(internal, storage.directoryOf(tree("primary:")))
        assertEquals(File("/storage/12AB-34CD/Movies"), storage.directoryOf(tree("12AB-34CD:Movies")))
        assertEquals(File("/a/b"), storage.directoryOf(tree("raw:/a/b", "com.android.providers.downloads.documents")))
        assertNull(storage.directoryOf(tree("acc=1;doc=5", "com.google.android.apps.docs.storage")))
    }

    @Test
    fun `the folder picker starts at the nearest folder that exists`() {
        val movies = File(internal, "Download/영화").apply { mkdirs() }
        val start = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/영화")
        assertEquals(start, storage.pickerStart(movies))
        assertEquals(start, storage.pickerStart(File(movies, "아직 없음/여기도 없음")))
        assertNull("저장소 바깥", storage.pickerStart(app.filesDir))
    }

    @Test
    fun `describes places in words`() {
        assertEquals("내부 저장소/Download", storage.describe("$internal/Download/"))
        assertEquals("내부 저장소", storage.describe(internal.path))
        assertEquals("12AB-34CD/Movies", storage.describe("/storage/12AB-34CD/Movies"))
        assertEquals("/data/x", storage.describe("/data/x"))
    }

    @Test
    fun `checks a folder by writing to it and cleans up`() = runBlocking {
        val base = File(app.filesDir, "base").apply { mkdirs() }
        val target = File(base, "a/b")
        assertTrue(storage.canWrite(target))
        assertEquals("확인하느라 만든 폴더가 남음", emptyList<File>(), base.listFiles()!!.toList())
        val file = File(base, "file").apply { writeText("x") }
        assertFalse(storage.canWrite(File(file, "sub")))
        assertTrue(file.exists())
    }

    @Test
    fun `mime types`() {
        assertEquals("application/octet-stream", Storage.mimeType("noextension"))
    }
}
