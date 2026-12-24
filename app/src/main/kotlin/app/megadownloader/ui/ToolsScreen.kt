package app.megadownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.megadownloader.R
import app.megadownloader.core.link.ContainerException
import app.megadownloader.core.link.LinkCodec
import app.megadownloader.core.settings.ElcAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tool(val label: Int, val help: Int) {
    ENCODE(R.string.tool_encode, R.string.tool_encode_help),
    ELC(R.string.tool_elc, R.string.tool_elc_help),
}

/** 링크를 다른 형식으로 바꾸는 도구들. */
@Composable
fun ToolsScreen(model: MainViewModel, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val settings by model.container.settings.collectAsStateWithLifecycle()
    var tool by rememberSaveable { mutableStateOf(Tool.ENCODE) }
    var input by rememberSaveable { mutableStateOf("") }
    var output by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var account by remember { mutableStateOf<ElcAccount?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current

    fun convert() {
        // 결과가 키보드에 가려지지 않게 한다.
        keyboard?.hide()
        busy = true
        problem = null
        output = ""
        scope.launch {
            try {
                val links = withContext(Dispatchers.Default) { model.container.resolver.resolve(input) }.links
                output = if (tool == Tool.ENCODE) {
                    links.filterNot { it.hidden }.mapNotNull(LinkCodec::encode).joinToString("\n")
                } else {
                    if (links.isEmpty()) "" else model.container.containers.createElc(links, account)
                }
                if (output.isEmpty()) problem = resources.getString(if (links.isEmpty()) R.string.links_not_found else R.string.tool_nothing)
            } catch (e: ContainerException) {
                problem = context.describe(e)
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = { BackBar(stringResource(R.string.tools_title), model::back) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Tool.entries.forEachIndexed { index, choice ->
                    SegmentedButton(
                        selected = tool == choice,
                        onClick = {
                            tool = choice
                            output = ""
                            problem = null
                        },
                        shape = SegmentedButtonDefaults.itemShape(index, Tool.entries.size),
                        label = { Text(stringResource(choice.label)) },
                    )
                }
            }
            Text(stringResource(tool.help), color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).testTag("toolInput"),
                label = { Text(stringResource(R.string.links)) },
                supportingText = problem?.let { { Text(it) } },
                isError = problem != null,
                keyboardOptions = LINK_KEYBOARD,
                minLines = 4,
            )
            if (tool == Tool.ELC) {
                ClickRow(stringResource(R.string.elc_account), account?.alias ?: stringResource(R.string.elc_no_account)) { choosing = true }
            }
            Button(::convert, enabled = input.isNotBlank() && !busy) { Text(stringResource(R.string.action_convert)) }
            if (output.isNotEmpty()) {
                OutlinedTextField(
                    value = output,
                    onValueChange = {},
                    modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).testTag("toolOutput"),
                    readOnly = true,
                    label = { Text(stringResource(R.string.tool_result)) },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ model.copy(output) }) { Text(stringResource(R.string.action_copy)) }
                    FilledTonalButton({ model.share(output) }) { Text(stringResource(R.string.action_share)) }
                }
            }
        }
    }
    if (choosing) {
        ChoiceDialog(
            title = stringResource(R.string.elc_account),
            options = listOf<Pair<ElcAccount?, String>>(null to stringResource(R.string.elc_no_account)) + settings.elcAccounts.map { it to it.alias },
            selected = account,
            onDismiss = { choosing = false },
        ) {
            account = it
            choosing = false
        }
    }
}
