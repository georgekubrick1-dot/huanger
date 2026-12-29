package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.prompt.PersonaPrompt
import ai.xianhuang.agent.settings.CustomPersona
import ai.xianhuang.agent.settings.PersonaChoice
import ai.xianhuang.agent.settings.PersonaStore
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** 内置人格在界面上的名字和一句说明;默认人格就是平时的晃儿。 */
@Composable
internal fun personaLabel(choice: PersonaChoice): Pair<String, String> = when (choice) {
    PersonaChoice.Default -> stringResource(R.string.persona_default_name) to stringResource(R.string.persona_default_desc)
    is PersonaChoice.Preset -> when (choice.id) {
        "warm" -> stringResource(R.string.persona_warm) to stringResource(R.string.persona_warm_desc)
        "brief" -> stringResource(R.string.persona_brief) to stringResource(R.string.persona_brief_desc)
        "playful" -> stringResource(R.string.persona_playful) to stringResource(R.string.persona_playful_desc)
        else -> stringResource(R.string.persona_formal) to stringResource(R.string.persona_formal_desc)
    }
    is PersonaChoice.Custom -> choice.persona.name to choice.persona.prompt.lineSequence().first().take(40)
}

/** 人格编辑框里能不能保存:名字、正文都不空,不超长。 */
internal fun personaInputValid(name: String, prompt: String): Boolean =
    name.isNotBlank() && name.trim().length <= PersonaPrompt.MAX_NAME && prompt.isNotBlank() && prompt.trim().length <= PersonaPrompt.MAX_PROMPT_CHARS

/**
 * 设置 › 人格与朗读:新对话默认用哪个人格(默认就是平时的晃儿)、自己写的人格(新建、编辑、删除)、自动朗读回复开关(默认关)。
 * 单个对话的人格在对话页右上角的人格按钮里换,见 [PersonaPickerDialog]。自己写的那几行右边有编辑图标,点整行设为新对话默认。
 */
@Composable
internal fun PersonaScreen(
    store: PersonaStore,
    autoRead: Boolean,
    onAutoRead: (Boolean) -> Unit,
    onBack: () -> Unit,
    /** 晃儿给我的话回表情(0.7.2.12);默认开。 */
    reactions: Boolean = true,
    onReactions: (Boolean) -> Unit = {},
) {
    val custom by store.custom.collectAsState()
    val defaultId by store.defaultId.collectAsState()
    var editing by remember { mutableStateOf<CustomPersona?>(null) }
    var adding by remember { mutableStateOf(false) }
    PageScaffold(stringResource(R.string.persona_title), onBack) {
        GroupLabel(stringResource(R.string.persona_new_chats))
        GroupCard {
            remember(custom) { store.all() }.forEachIndexed { i, choice ->
                val (title, sub) = personaLabel(choice)
                ListRow(null, title, sub, first = i == 0, onClick = { store.setDefault(choice.id) },
                    onLongClick = (choice as? PersonaChoice.Custom)?.let { c -> { editing = c.persona } }) {
                    if (choice.id == defaultId) Icon(HuangerIcons.Check, null, Modifier.size(18.dp).testTag("persona-default-${choice.id}"), tint = HuangerTheme.colors.accent)
                    if (choice is PersonaChoice.Custom) {
                        androidx.compose.material3.IconButton({ editing = choice.persona }, Modifier.testTag("persona-edit-${choice.id}")) {
                            Icon(HuangerIcons.Edit, stringResource(R.string.persona_edit), Modifier.size(18.dp), tint = HuangerTheme.colors.ink3)
                        }
                    }
                }
            }
            if (custom.size < PersonaStore.MAX_CUSTOM) {
                ListRow(HuangerIcons.Plus, stringResource(R.string.persona_add), onClick = { adding = true })
            }
        }
        FooterNote(stringResource(R.string.persona_safety_note), Modifier.testTag("persona-safety-note"))

        GroupLabel(stringResource(R.string.persona_read_section))
        GroupCard {
            ListRow(HuangerIcons.Speaker, stringResource(R.string.persona_auto_read), stringResource(R.string.persona_auto_read_sub), first = true,
                onClick = { onAutoRead(!autoRead) }) {
                ai.xianhuang.agent.ui.components.HuangerSwitch(autoRead, onAutoRead, Modifier.testTag("persona-auto-read-switch"))
            }
            ListRow(HuangerIcons.Heart, stringResource(R.string.persona_reactions), stringResource(R.string.persona_reactions_sub),
                onClick = { onReactions(!reactions) }) {
                ai.xianhuang.agent.ui.components.HuangerSwitch(reactions, onReactions, Modifier.testTag("persona-reactions-switch"))
            }
        }
    }
    if (adding || editing != null) {
        val e = editing
        PersonaEditDialog(
            initialName = e?.name.orEmpty(), initialPrompt = e?.prompt.orEmpty(), editing = e != null,
            onSave = { n, p ->
                val ok = if (e == null) store.add(n, p).isSuccess else store.update(e.id, n, p).isSuccess
                if (ok) { adding = false; editing = null }
                ok
            },
            onDelete = e?.let { { store.delete(it.id); editing = null } },
            onDismiss = { adding = false; editing = null },
        )
    }
}

@Composable
private fun PersonaEditDialog(
    initialName: String,
    initialPrompt: String,
    editing: Boolean,
    onSave: (String, String) -> Boolean,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var prompt by remember { mutableStateOf(initialPrompt) }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (editing) R.string.persona_edit else R.string.persona_add)) },
        text = {
            Column {
                OutlinedTextField(name, { name = it.take(PersonaPrompt.MAX_NAME); invalid = false }, Modifier.fillMaxWidth().testTag("persona-name"),
                    label = { Text(stringResource(R.string.persona_name_hint)) }, singleLine = true)
                OutlinedTextField(prompt, { prompt = it.take(PersonaPrompt.MAX_PROMPT_CHARS); invalid = false },
                    Modifier.fillMaxWidth().padding(top = 8.dp).testTag("persona-prompt"),
                    placeholder = { Text(stringResource(R.string.persona_prompt_hint)) }, minLines = 3, maxLines = 6)
                if (invalid) Text(stringResource(R.string.persona_invalid, PersonaPrompt.MAX_PROMPT_CHARS), Modifier.padding(top = 4.dp), color = HuangerTheme.colors.bad)
            }
        },
        confirmButton = {
            TextButton({ if (!personaInputValid(name, prompt) || !onSave(name, prompt)) invalid = true }, Modifier.testTag("persona-save")) {
                Text(stringResource(R.string.persona_save))
            }
        },
        dismissButton = {
            if (onDelete != null) TextButton(onDelete, Modifier.testTag("persona-delete")) { Text(stringResource(R.string.persona_delete), color = HuangerTheme.colors.bad) }
            else TextButton(onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** 给一个对话换人格:列出全部人格,当前的打勾;选了从下一句起生效。 */
@Composable
internal fun PersonaPickerDialog(store: PersonaStore, current: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val custom by store.custom.collectAsState()
    val selected = store.find(current)?.id ?: PersonaPrompt.DEFAULT
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.persona_for_chat)) },
        text = {
            Column(Modifier.testTag("persona-picker").verticalScroll(rememberScrollState())) {
                remember(custom) { store.all() }.forEachIndexed { i, choice ->
                    val (title, sub) = personaLabel(choice)
                    ListRow(null, title, sub, first = i == 0, onClick = { onPick(choice.id) }) {
                        if (choice.id == selected) Icon(HuangerIcons.Check, null, Modifier.size(18.dp).testTag("persona-picked-${choice.id}"), tint = HuangerTheme.colors.accent)
                    }
                }
                if (current != null && store.find(current) == null) {
                    Text(stringResource(R.string.persona_deleted), Modifier.padding(top = 6.dp), color = HuangerTheme.colors.ink3)
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
