package app.megadownloader.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.megadownloader.R
import kotlinx.coroutines.flow.first

// 여러 화면이 함께 쓰는 작은 부품들.

/** @param label 화면 읽기 프로그램이 읽을 이름. 옆에 같은 뜻의 글이 있으면 null. */
@Composable
fun AppIcon(@DrawableRes icon: Int, label: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(painterResource(icon), label, modifier, tint)

@Composable
fun ActionIcon(@DrawableRes icon: Int, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick, modifier, enabled) { AppIcon(icon, label) }

@Composable
fun BackBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) = TopAppBar(
    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    navigationIcon = { ActionIcon(R.drawable.ic_arrow_back, stringResource(R.string.action_back), onClick = onBack) },
    actions = { actions() },
)

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    text = text,
    modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
)

/** 제목과 설명, 오른쪽 부품으로 된 한 줄. */
@Composable
fun SettingRow(
    title: String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    summaryColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    trailing: @Composable () -> Unit = {},
) {
    val alpha = if (enabled) 1f else 0.38f
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) AppIcon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            if (!summary.isNullOrEmpty()) {
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = summaryColor.copy(alpha = alpha))
            }
        }
        trailing()
    }
}

@Composable
fun ClickRow(
    title: String,
    summary: String? = null,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    summaryColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) = SettingRow(
    title = title,
    modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
    summary = summary,
    summaryColor = summaryColor,
    icon = icon,
    enabled = enabled,
    trailing = trailing,
)

/** 줄 어디를 눌러도 바뀌는 스위치. */
@Composable
fun SwitchRow(title: String, checked: Boolean, summary: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) =
    SettingRow(
        title = title,
        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        summary = summary,
        enabled = enabled,
        trailing = { Switch(checked, onCheckedChange = null, enabled = enabled) },
    )

@Composable
fun CheckRow(title: String, checked: Boolean, summary: String? = null, onChange: (Boolean) -> Unit) = Row(
    modifier = Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Checkbox(checked, onCheckedChange = null)
    Column {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (summary != null) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 내용이 길어도 단추가 밀려나지 않는 대화상자. */
@Composable
fun FormDialog(
    title: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    enabled: Boolean = true,
    destructive: Boolean = false,
    extra: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } },
    confirmButton = {
        TextButton(onConfirm, Modifier.testTag("confirm"), enabled = enabled) {
            Text(confirm, color = if (destructive && enabled) MaterialTheme.colorScheme.error else Color.Unspecified)
        }
    },
    dismissButton = {
        extra()
        TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) }
    },
)

/** 글 한 줄을 고치는 대화상자. [problem]이 돌려준 문장이 있으면 그 까닭을 보여 주고 저장하지 못하게 한다. */
@Composable
fun TextDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    label: String? = null,
    help: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    confirm: String = stringResource(R.string.action_save),
    problem: @Composable (String) -> String? = { null },
    onSave: (String) -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(initial) }
    val message = problem(value)
    // 암호에서는 앞뒤의 빈칸도 암호의 일부다.
    fun save() = onSave(if (keyboard == KeyboardType.Password) value else value.trim())
    FormDialog(
        title = title,
        confirm = confirm,
        onDismiss = onDismiss,
        onConfirm = ::save,
        enabled = message == null,
    ) {
        if (help != null) Text(help)
        InputField(
            value = value,
            onChange = { value = it },
            label = label,
            keyboard = keyboard,
            error = message?.takeIf { value.isNotEmpty() },
            autoFocus = true,
            onDone = { if (message == null) save() },
        )
    }
}

/** 링크를 넣는 칸의 키보드. 자동 고침이 링크를 망가뜨리지 않게 한다. */
val LINK_KEYBOARD = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)

/** 한 줄 입력칸. 비밀번호면 가려 두고 눈 모양 단추로 볼 수 있게 한다. */
@Composable
fun InputField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    help: String? = null,
    error: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    enabled: Boolean = true,
    autoFocus: Boolean = false,
    onDone: (() -> Unit)? = null,
) {
    val secret = keyboard == KeyboardType.Password
    var visible by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // 이미 든 값을 고치기 쉽게 커서를 끝에 둔다. 숫자나 암호는 통째로 바꾸는 일이 많으므로 모두 선택해 둔다.
    var field by remember {
        val start = if (autoFocus && (secret || keyboard == KeyboardType.Number)) 0 else value.length
        mutableStateOf(TextFieldValue(value, TextRange(start, value.length)))
    }
    OutlinedTextField(
        value = if (field.text == value) field else TextFieldValue(value, TextRange(value.length)),
        onValueChange = {
            field = it
            if (it.text != value) onChange(it.text)
        },
        modifier = modifier.fillMaxWidth().focusRequester(focus),
        enabled = enabled,
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = (error ?: help)?.let { { Text(it) } },
        isError = error != null,
        singleLine = true,
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = keyboard,
            imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = if (onDone != null) KeyboardActions(onDone = { onDone() }) else KeyboardActions.Default,
        trailingIcon = if (!secret) null else {
            {
                if (visible) {
                    ActionIcon(R.drawable.ic_visibility_off, stringResource(R.string.password_hide)) { visible = false }
                } else {
                    ActionIcon(R.drawable.ic_visibility, stringResource(R.string.password_show)) { visible = true }
                }
            }
        },
    )
    if (autoFocus) {
        val window = LocalWindowInfo.current
        val keyboardController = LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) {
            // 대화상자가 앞에 나오기 전에 부르면 옛 버전에서는 커서만 놓이고 키보드가 뜨지 않는다.
            snapshotFlow { window.isWindowFocused }.first { it }
            focus.requestFocus()
            keyboardController?.show()
        }
    }
}

/** 여럿 가운데 하나를 고르는 대화상자. 고르면 바로 닫힌다. */
@Composable
fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, selected: T, onDismiss: () -> Unit, onSelect: (T) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for ((value, label) in options) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .selectable(value == selected, role = Role.RadioButton) { onSelect(value) }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(value == selected, onClick = null)
                    Text(label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    },
    confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.action_cancel)) } },
)

/** 목록이 비었을 때 보여 주는 안내. */
@Composable
fun EmptyState(@DrawableRes icon: Int, title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) = Column(
    modifier = modifier.padding(32.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
) {
    AppIcon(icon, null, Modifier.size(56.dp), MaterialTheme.colorScheme.outline)
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
    action()
}
