@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package dev.cluvex.zedsecure.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.cluvex.zedsecure.shared.resources.Res
import dev.cluvex.zedsecure.shared.resources.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import dev.cluvex.zedsecure.ui.glass.Glass
import dev.cluvex.zedsecure.ui.glass.GlassArtBadge
import dev.cluvex.zedsecure.ui.glass.GlassBanner
import dev.cluvex.zedsecure.ui.glass.GlassBusy
import dev.cluvex.zedsecure.ui.glass.GlassChip
import dev.cluvex.zedsecure.ui.glass.GlassChoiceRow
import dev.cluvex.zedsecure.ui.glass.GlassChoices
import dev.cluvex.zedsecure.ui.glass.GlassInfoRow
import dev.cluvex.zedsecure.ui.glass.GlassListRow
import dev.cluvex.zedsecure.ui.glass.GlassRow
import dev.cluvex.zedsecure.ui.glass.GlassRowIcon
import dev.cluvex.zedsecure.ui.glass.GlassSectionHeader
import dev.cluvex.zedsecure.ui.glass.GlassSettingsGroup
import dev.cluvex.zedsecure.ui.glass.GlassSettingsHeader
import dev.cluvex.zedsecure.ui.glass.GlassSettingsPage
import dev.cluvex.zedsecure.ui.glass.GlassSwitchRow

@Composable
fun segmentColor(): Color = MaterialTheme.colorScheme.surfaceContainerHigh

@Composable
fun SettingsGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    inset: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    GlassSettingsGroup(title, modifier, content)
}

@Composable
fun SettingsGroupLabel(title: String, modifier: Modifier = Modifier) {
    GlassSectionHeader(title, modifier)
}

@Composable
fun SettingsSegment(
    modifier: Modifier = Modifier,
    interactionSource: InteractionSource? = null,
    color: Color = segmentColor(),
    brush: Brush? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth(), content = content)
}

@Composable
fun SettingsRow(
    title: String,
    description: String? = null,
    enabled: Boolean = true,
    art: SettingsArt? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    GlassRow(
        title = title,
        subtitle = description,
        enabled = enabled,
        leading = art?.let { { GlassArtBadge(it) } },
        trailing = trailing,
        onClick = onClick,
    )
}

@Composable
fun SettingsActionRow(
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    art: SettingsArt? = null,
    onClick: () -> Unit,
) {
    SettingsRow(title = title, description = summary, enabled = enabled, art = art, onClick = onClick)
}

@Composable
fun SettingsMenuRow(
    title: String,
    subtitle: String? = null,
    leadingIcon: DrawableResource? = null,
    iconTint: Color? = null,
    art: SettingsArt? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    GlassRow(
        title = title,
        subtitle = subtitle,
        leading = when {
            art != null -> { { GlassArtBadge(art) } }
            leadingIcon != null -> { { GlassRowIcon(leadingIcon, iconTint ?: Glass.colors.tint) } }
            else -> null
        },
        trailing = trailing,
        chevron = trailing == null,
        onClick = onClick,
    )
}

@Composable
fun SettingsBannerRow(
    title: String,
    subtitle: String,
    art: SettingsArt,
    onClick: () -> Unit,
) {
    GlassBanner(title, subtitle, art, onClick)
}

@Composable
fun SettingsSwitchRow(
    title: String,
    summary: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    GlassSwitchRow(title = title, checked = checked, onCheckedChange = onCheckedChange, subtitle = summary, enabled = enabled)
}

@Composable
fun SettingsEditRow(
    title: String,
    value: String,
    enabled: Boolean = true,
    isPassword: Boolean = false,
    numeric: Boolean = false,
    placeholder: String? = null,
    onValueChanged: (String) -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }
    val description = when {
        isPassword && value.isNotEmpty() -> "••••••"
        value.isNotEmpty() -> value
        else -> placeholder
    }

    GlassRow(
        title = title,
        subtitle = description,
        enabled = enabled,
        chevron = true,
        onClick = { showDialog = true },
    )

    if (showDialog) {
        var text by remember { mutableStateOf(value) }
        var reveal by remember { mutableStateOf(false) }
        val save = {
            showDialog = false
            onValueChanged(text.trim())
        }
        AlertDialog(
            onDismissRequest = { showDialog = false },
            icon = {
                Icon(
                    painterResource(Res.drawable.ic_edit),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                )
            },
            title = { Text(title, style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                if (isPassword) dev.cluvex.zedsecure.ui.platform.SecureWindow()
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    placeholder = placeholder?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    visualTransformation = if (isPassword && !reveal) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    trailingIcon = if (isPassword) {
                        {
                            Icon(
                                painterResource(
                                    if (reveal) Res.drawable.ic_visibility_off
                                    else Res.drawable.ic_visibility,
                                ),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clickable { reveal = !reveal },
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = save) { Text(stringResource(Res.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }
}

private const val InlineChoiceLimit = 3
private const val InlineLabelLimit = 13

@Composable
fun <T> SettingsListRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean = true,
    onSelected: (T) -> Unit,
) {
    val noneLabel = stringResource(Res.string.option_none)
    val labelled = options.map { (value, label) -> value to label.ifBlank { noneLabel } }
    val inline = labelled.size in 2..InlineChoiceLimit && labelled.all { it.second.length <= InlineLabelLimit }
    if (inline) {
        SettingsChoiceRow(title, null, labelled, selected, enabled, onSelected = onSelected)
        return
    }
    GlassListRow(title, labelled, selected, enabled, onSelected)
}

@Composable
fun ChoiceChip(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    GlassChip(label, selected, enabled, onClick)
}

@Composable
fun <T> SettingsChoiceRow(
    title: String,
    summary: String?,
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean = true,
    icons: List<DrawableResource>? = null,
    onSelected: (T) -> Unit,
) {
    GlassChoiceRow(title, summary, options, selected, enabled, onSelected)
}

@Composable
fun <T> ConnectedChoices(
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean = true,
    icons: List<DrawableResource>? = null,
    onSelected: (T) -> Unit,
) {
    GlassChoices(options, selected, enabled, onSelected)
}

@Composable
fun SettingsInfoRow(title: String, body: String) {
    GlassInfoRow(title, body)
}

@Composable
fun SettingsBusyIndicator() {
    GlassBusy()
}

typealias ColumnScopeAlias = ColumnScope

@Composable
fun SettingsHeader(
    title: String,
    subtitle: String? = null,
    art: SettingsArt? = null,
    titleIcon: DrawableResource? = null,
    scroll: ScrollState? = null,
    modifier: Modifier = Modifier,
) {
    GlassSettingsHeader(title, modifier)
}

@Composable
fun SettingsPageScaffold(
    title: String,
    subtitle: String? = null,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    titleIcon: DrawableResource? = null,
    art: SettingsArt? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassSettingsPage(title = title, contentPadding = contentPadding, modifier = modifier, content = content)
}
