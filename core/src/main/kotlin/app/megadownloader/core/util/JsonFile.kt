package app.megadownloader.core.util

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * JSON 파일 하나에 상태를 저장한다.
 *
 * 임시 파일에 먼저 쓰고 이름을 바꾸므로 저장 중에 앱이 죽어도 이전 내용이 남는다.
 * 주 파일이 손상되면 `.bak`에서 되살린다.
 */
class JsonFile<T>(private val file: File, private val serializer: KSerializer<T>) {
    private val backup = File(file.path + ".bak")

    @Synchronized
    fun read(): T? = readFrom(file) ?: readFrom(backup)

    /** @return 저장한 바이트 수 */
    @Synchronized
    @Throws(IOException::class)
    fun write(value: T): Long {
        val bytes = JSON.encodeToString(serializer, value).toByteArray(Charsets.UTF_8)
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
        if (file.exists()) {
            backup.delete()
            file.renameTo(backup)
        }
        if (!temporary.renameTo(file)) throw IOException("저장 실패: ${file.name}")
        return bytes.size.toLong()
    }

    @Synchronized
    fun delete() {
        file.delete()
        backup.delete()
    }

    private fun readFrom(source: File): T? = try {
        if (source.isFile) JSON.decodeFromString(serializer, source.readText()) else null
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    }
}
