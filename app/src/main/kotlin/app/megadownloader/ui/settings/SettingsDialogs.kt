package app.megadownloader.ui.settings

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import app.megadownloader.R
import app.megadownloader.core.link.ElcContainer
import app.megadownloader.core.settings.ElcAccount
import app.megadownloader.core.settings.ProxySettings
import app.megadownloader.ui.CheckRow
import app.megadownloader.ui.ClickRow
import app.megadownloader.ui.FormDialog
import app.megadownloader.ui.InputField
import app.megadownloader.ui.MainViewModel
import app.megadownloader.ui.SectionTitle

@Composable
fun ProxyDialog(initial: ProxySettings, onDismiss: () -> Unit, onSave: (ProxySettings) -> Unit) {
    var enabled by rememberSaveable { mutableStateOf(initial.enabled) }
    var host by rememberSaveable { mutableStateOf(initial.host) }
    var port by rememberSaveable { mutableStateOf(initial.port.toString()) }
    var user by rememberSaveable { mutableStateOf(initial.user) }
    var password by rememberSaveable { mutableStateOf(initial.password) }
    val proxy = ProxySettings(enabled, host.trim(), port.trim().toIntOrNull() ?: 0, user.trim(), password)
    FormDialog(
        title = stringResource(R.string.proxy),
        confirm = stringResource(R.string.action_save),
        onDismiss = onDismiss,
        onConfirm = { onSave(proxy) },
        enabled = !enabled || proxy.isActive,
    ) {
        Text(stringResource(R.string.proxy_help))
        CheckRow(stringResource(R.string.proxy_use), enabled) { enabled = it }
        InputField(host, { host = it }, label = stringResource(R.string.proxy_host), enabled = enabled, keyboard = KeyboardType.Uri)
        InputField(
            value = port,
            onChange = { port = it },
            label = stringResource(R.string.port),
            enabled = enabled,
            keyboard = KeyboardType.Number,
            error = if (enabled && proxy.port !in 1..65535) stringResource(R.string.number_invalid) else null,
        )
        InputField(user, { user = it }, label = stringResource(R.string.proxy_user), enabled = enabled)
        InputField(
            password,
            { password = it },
            label = stringResource(R.string.password),
            enabled = enabled,
            keyboard = KeyboardType.Password,
        )
    }
}

/** ELC 링크를 열거나 만들 때 쓰는 서버 계정들. */
@Composable
fun Accounts(model: MainViewModel, accounts: List<ElcAccount>) {
    // null이면 닫힘, -1이면 새 계정, 그 밖에는 고칠 계정의 순서.
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    SectionTitle(stringResource(R.string.section_elc))
    accounts.forEachIndexed { index, account -> ClickRow(account.alias, account.url) { editing = index } }
    ClickRow(stringResource(R.string.elc_add), stringResource(R.string.elc_help), R.drawable.ic_add) { editing = NEW }

    val index = editing ?: return
    AccountDialog(
        initial = accounts.getOrNull(index),
        onDismiss = { editing = null },
        onDelete = {
            model.updateSettings { it.copy(elcAccounts = it.elcAccounts.filterIndexed { i, _ -> i != index }) }
            editing = null
        },
    ) { account ->
        model.updateSettings { settings ->
            val list = settings.elcAccounts
            settings.copy(elcAccounts = if (index in list.indices) list.mapIndexed { i, old -> if (i == index) account else old } else list + account)
        }
        editing = null
    }
}

@Composable
private fun AccountDialog(initial: ElcAccount?, onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (ElcAccount) -> Unit) {
    var alias by rememberSaveable { mutableStateOf(initial?.alias.orEmpty()) }
    var url by rememberSaveable { mutableStateOf(initial?.url.orEmpty()) }
    var user by rememberSaveable { mutableStateOf(initial?.user.orEmpty()) }
    var key by rememberSaveable { mutableStateOf(initial?.apiKey.orEmpty()) }
    // 계정 정보는 암호화된 연결로만 보낸다.
    val insecure = url.isNotBlank() && !url.trim().startsWith("https://", ignoreCase = true)
    FormDialog(
        title = stringResource(R.string.elc_account),
        confirm = stringResource(R.string.action_save),
        onDismiss = onDismiss,
        onConfirm = { onSave(ElcAccount(alias.trim().ifEmpty { url.trim() }, url.trim(), user.trim(), key.trim())) },
        enabled = url.isNotBlank() && !insecure,
        extra = { if (initial != null) TextButton(onDelete) { Text(stringResource(R.string.action_delete)) } },
    ) {
        InputField(
            value = url,
            onChange = { text ->
                // 서버가 나눠 주는 mega://configelc? 링크를 붙여 넣으면 나머지 칸도 채운다.
                val account = ElcContainer.parseAccount(text)
                if (account == null) url = text else {
                    alias = account.alias
                    url = account.url
                    user = account.user
                    key = account.apiKey
                }
            },
            label = stringResource(R.string.elc_url),
            help = stringResource(R.string.elc_url_help),
            error = if (insecure) stringResource(R.string.elc_https_only) else null,
            keyboard = KeyboardType.Uri,
        )
        InputField(alias, { alias = it }, label = stringResource(R.string.elc_alias))
        InputField(user, { user = it }, label = stringResource(R.string.elc_user))
        InputField(key, { key = it }, label = stringResource(R.string.elc_key), keyboard = KeyboardType.Password)
    }
}

private const val NEW = -1
