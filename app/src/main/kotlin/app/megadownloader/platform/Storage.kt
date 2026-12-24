package app.megadownloader.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import app.megadownloader.BuildConfig
import app.megadownloader.R
import app.megadownloader.core.server.MimeTypes
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 받은 파일을 어디에 두고 어떻게 여는지. */
class Storage(private val context: Context) {
    private val primary: File get() = Environment.getExternalStorageDirectory()

    /** 공용 Download 폴더 아래. Android 11부터는 권한 없이도 쓸 수 있고, 그 전에는 저장소 권한이 있어야 한다. */
    val sharedDirectory: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)

    /** 저장 위치를 정하지 않았을 때 쓸 폴더. 권한을 주지 않았으면 앱 전용 폴더에라도 받는다. */
    fun defaultDirectory(): File =
        if (hasPermission) sharedDirectory else File(context.getExternalFilesDir(null) ?: context.filesDir, FOLDER)

    /** [sharedDirectory]에 쓸 수 있는지. */
    val hasPermission: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** "모든 파일에 대한 접근"을 허용했는지. Download 폴더 밖에 저장하려면 필요하다. */
    val hasFullAccess: Boolean
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else hasPermission

    /** 실제로 파일을 만들어 본다. 권한 규칙이 기기와 폴더마다 달라 미리 따지는 것보다 확실하다. */
    suspend fun canWrite(directory: File): Boolean = withContext(Dispatchers.IO) {
        val created = generateSequence(directory) { it.parentFile }.takeWhile { !it.exists() }.toList()
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return@withContext false
            val probe = File.createTempFile("megadownloader", ".tmp", directory)
            probe.delete()
            true
        } catch (_: IOException) {
            false
        } finally {
            created.forEach { it.delete() }
        }
    }

    /** 남은 공간. 아직 만들지 않은 폴더면 그 위의 폴더를 본다. */
    // 시스템이 비워 줄 수 있는 다른 앱의 캐시는 따로 요청해야만 비워지므로 세지 않는다.
    @SuppressLint("UsableSpace")
    fun freeSpace(directory: File): Long =
        generateSequence(directory) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0

    /** 폴더 선택 화면이 돌려준 주소를 실제 경로로 바꾼다. 클라우드처럼 경로가 없는 곳이면 null. */
    fun directoryOf(tree: Uri): File? {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        val (volume, path) = id.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val root = when {
            tree.authority == DOWNLOADS_AUTHORITY && volume == "raw" -> return File(path)
            tree.authority == DOWNLOADS_AUTHORITY && id == "downloads" ->
                return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            tree.authority != EXTERNAL_AUTHORITY -> return null
            volume == "primary" -> primary
            volume == "home" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            else -> File("/storage", volume)
        }
        return if (path.isEmpty()) root else File(root, path)
    }

    /** 화면에 보여 줄 위치. 예: 내부 저장소/Download/MegaDownloader */
    fun describe(directory: String): String {
        val path = directory.trimEnd('/')
        val internal = primary.path
        if (path == internal || path.startsWith("$internal/")) {
            return context.getString(R.string.storage_internal) + path.removePrefix(internal)
        }
        val volume = path.removePrefix("/storage/").substringBefore('/')
        if (!path.startsWith("/storage/") || volume.isEmpty()) return path
        val name = context.getSystemService(StorageManager::class.java).storageVolumes
            .firstOrNull { it.uuid.equals(volume, ignoreCase = true) }
            ?.getDescription(context) ?: volume
        return name + path.removePrefix("/storage/$volume")
    }

    /** 새로 생긴 파일이 갤러리나 음악 앱에 바로 보이게 한다. */
    fun scan(paths: List<String>) {
        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
    }

    fun openIntent(file: File): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uriOf(file), mimeType(file.name))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    fun shareIntent(files: List<File>): Intent {
        val uris = ArrayList(files.map(::uriOf))
        val types = files.map { mimeType(it.name) }.distinct()
        val type = types.singleOrNull() ?: types.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*"
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        return intent.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** 시스템 파일 앱에서 폴더를 연다. */
    fun openDirectoryIntent(directory: File): Intent? = documentUri(directory)?.let {
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(it, DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** 폴더 선택 화면이 처음에 보여 줄 곳. [directory]를 아직 만들지 않았으면 그 위의 폴더다. */
    fun pickerStart(directory: File): Uri? =
        generateSequence(directory) { it.parentFile }.firstOrNull { it.isDirectory }?.let(::documentUri)

    /** 시스템의 파일 앱과 폴더 선택 화면이 쓰는 주소. 저장소 바깥의 폴더면 null. */
    private fun documentUri(directory: File): Uri? {
        val path = directory.path
        val internal = primary.path
        val id = when {
            path == internal || path.startsWith("$internal/") -> "primary:" + path.removePrefix(internal).trimStart('/')
            path.startsWith("/storage/") -> path.removePrefix("/storage/").let { it.substringBefore('/') + ":" + it.substringAfter('/', "") }
            else -> return null
        }
        return DocumentsContract.buildDocumentUri(EXTERNAL_AUTHORITY, id)
    }

    /** "모든 파일에 대한 접근" 설정 화면. Android 11 미만에는 없다. */
    @SuppressLint("InlinedApi")
    fun fullAccessIntent(): Intent? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) null else {
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null))
    }

    private fun uriOf(file: File): Uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", file)

    companion object {
        private const val FOLDER = "MegaDownloader"
        private const val EXTERNAL_AUTHORITY = "com.android.externalstorage.documents"
        private const val DOWNLOADS_AUTHORITY = "com.android.providers.downloads.documents"

        /** 시스템이 모르는 동영상 형식(옛 기기의 mkv 등)은 직접 가진 표에서 찾는다. */
        fun mimeType(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: MimeTypes.of(name)
    }
}
