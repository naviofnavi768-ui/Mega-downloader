package app.megadownloader.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.megadownloader.R
import app.megadownloader.core.util.EventLog
import java.util.Date
import java.util.Locale

/** 문제가 생겼을 때 살펴볼 동작 기록. 새 것이 위에 온다. */
@Composable
fun LogScreen(model: MainViewModel, snackbar: SnackbarHostState) {
    val entries by model.container.log.entries.collectAsStateWithLifecycle()
    var onlyProblems by rememberSaveable { mutableStateOf(false) }
    val shown = remember(entries, onlyProblems) {
        entries.asReversed().filter { !onlyProblems || it.level >= EventLog.Level.WARN }
    }
    Scaffold(
        topBar = {
            BackBar(stringResource(R.string.log_title), model::back) {
                ActionIcon(R.drawable.ic_share, stringResource(R.string.action_share), enabled = entries.isNotEmpty()) {
                    model.share(entries.takeLast(SHARED).joinToString("\n") { "${stamp(it.time)} ${it.level} ${it.message}" })
                }
                ActionIcon(R.drawable.ic_delete, stringResource(R.string.action_clear), enabled = entries.isNotEmpty()) {
                    model.container.log.clear()
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                FilterChip(
                    selected = onlyProblems,
                    onClick = { onlyProblems = !onlyProblems },
                    label = { Text(stringResource(R.string.log_only_problems)) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            if (shown.isEmpty()) item { Text(stringResource(R.string.log_empty), Modifier.padding(16.dp)) }
            items(shown) { entry ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stamp(entry.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SelectionContainer {
                        Text(
                            entry.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = when (entry.level) {
                                EventLog.Level.ERROR -> MaterialTheme.colorScheme.error
                                EventLog.Level.WARN -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

private fun stamp(time: Long): String =
    DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMddHHmmss"), Date(time)).toString()

/** 다른 앱에 한 번에 넘길 수 있는 글의 길이에는 한계가 있다. */
private const val SHARED = 300
