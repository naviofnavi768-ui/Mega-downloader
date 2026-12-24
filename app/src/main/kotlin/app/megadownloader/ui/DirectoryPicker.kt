package app.megadownloader.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.megadownloader.R
import java.io.File
import kotlinx.coroutines.launch

/**
 * 폴더 선택 화면을 여는 함수를 돌려준다. 실제로 쓸 수 있는 폴더일 때만 [onPicked]를 부르고,
 * 권한이 모자라면 허용할 수 있는 설정 화면으로 안내한다.
 */
@Composable
fun rememberDirectoryPicker(model: MainViewModel, onPicked: (String) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val storage = model.container.storage
    // 설정 화면에 다녀오는 사이 프로세스가 다시 만들어져도 고른 폴더를 잊지 않는다.
    var blocked by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by rememberSaveable { mutableStateOf(false) }

    val access = rememberLauncherForActivityResult(StartActivityForResult()) {
        val directory = blocked ?: return@rememberLauncherForActivityResult
        blocked = null
        scope.launch {
            if (storage.canWrite(File(directory))) onPicked(directory) else model.show(resources.getString(R.string.directory_not_writable))
        }
    }
    val picker = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val directory = storage.directoryOf(uri)
        if (directory == null) {
            model.show(resources.getString(R.string.directory_unsupported))
        } else {
            scope.launch {
                when {
                    storage.canWrite(directory) -> onPicked(directory.path)
                    storage.fullAccessIntent() == null || storage.hasFullAccess -> model.show(resources.getString(R.string.directory_not_writable))
                    else -> {
                        blocked = directory.path
                        asking = true
                    }
                }
            }
        }
    }

    if (asking) {
        FormDialog(
            title = stringResource(R.string.full_access_title),
            confirm = stringResource(R.string.action_open_settings),
            onDismiss = {
                asking = false
                blocked = null
            },
            onConfirm = {
                asking = false
                storage.fullAccessIntent()?.let(access::launch)
            },
        ) {
            Text(stringResource(R.string.full_access_reason, storage.describe(blocked.orEmpty())))
        }
    }
    return {
        try {
            picker.launch(null)
        } catch (_: ActivityNotFoundException) {
            model.show(resources.getString(R.string.directory_no_picker))
        }
    }
}
