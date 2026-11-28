package com.patronhubdevs.quicknotes.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow

/** Light confirmation tick for deliberate actions (buttons, toggles). Never used on scroll or passive state changes. */
@Composable
fun rememberTick(): () -> Unit { val h = LocalHapticFeedback.current; return remember(h) { { h.performHapticFeedback(HapticFeedbackType.TextHandleMove) } } }

// ---------------------------------------------------------------- app bar

/** Standard top bar: 56dp, surface colour, hairline divider (no shadow), status-bar inset handled, title is a screen-reader heading. */
@Composable
fun QnTopBar(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Surface(modifier, color = MaterialTheme.colorScheme.surface) {
        Column {
            Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).height(56.dp).padding(horizontal = Space.x1),
                verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } else Spacer(Modifier.width(Space.x3))
                Text(title, Modifier.weight(1f).padding(horizontal = Space.x2).semantics { heading() }, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                actions()
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/**
 * Wraps screen content: caps the width on tablets/landscape (centred), applies horizontal display-cutout insets and standard padding.
 * [scroll] = false is for screens that host their own LazyColumn (the Column then simply fills the height it is given).
 */
@Composable
fun ContentColumn(modifier: Modifier = Modifier, maxWidth: androidx.compose.ui.unit.Dp = Space.contentMaxWidth, scroll: Boolean = true,
                  verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(Space.x4), contentPadding: PaddingValues = PaddingValues(Space.x4),
                  content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)), contentAlignment = Alignment.TopCenter) {
        val col = Modifier.widthIn(max = maxWidth).fillMaxWidth().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier.fillMaxHeight()).padding(contentPadding)
        Column(col, verticalArrangement = verticalArrangement, content = content)
    }
}

// ---------------------------------------------------------------- buttons

enum class QnButtonStyle { Primary, Secondary, Danger }

/** One button for the whole app: >= 48dp tall, optional leading icon, loading state (spinner + disabled), press scale + haptic tick. */
@Composable
fun QnButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, style: QnButtonStyle = QnButtonStyle.Primary, icon: ImageVector? = null,
             enabled: Boolean = true, loading: Boolean = false, fillWidth: Boolean = true) {
    val tick = rememberTick(); val reduced = LocalReducedMotion.current
    val src = remember { MutableInteractionSource() }; val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && !reduced) 0.98f else 1f, tween(if (reduced) 0 else 90), label = "press")
    val m = modifier.then(if (fillWidth) Modifier.fillMaxWidth() else Modifier).heightIn(min = Space.touch).graphicsLayer { scaleX = scale; scaleY = scale }
    val go = { tick(); onClick() }
    val content: @Composable RowScope.() -> Unit = {
        if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
        else if (icon != null) Icon(icon, contentDescription = null, Modifier.size(18.dp))
        if (loading || icon != null) Spacer(Modifier.width(Space.x2))
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    when (style) {
        QnButtonStyle.Primary -> Button(onClick = go, modifier = m, enabled = enabled && !loading, shape = QnShapes.medium, interactionSource = src, content = content)
        QnButtonStyle.Secondary -> OutlinedButton(onClick = go, modifier = m, enabled = enabled && !loading, shape = QnShapes.medium, interactionSource = src, content = content)
        QnButtonStyle.Danger -> Button(onClick = go, modifier = m, enabled = enabled && !loading, shape = QnShapes.medium, interactionSource = src,
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError), content = content)
    }
}

// ---------------------------------------------------------------- fields

/** Outlined field with built-in validation text: [error] wins over [helper]; the message (not only the colour) carries the state. */
@Composable
fun QnTextField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, error: String? = null, helper: String? = null,
                leadingIcon: ImageVector? = null, singleLine: Boolean = true, keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
                keyboardActions: KeyboardActions = KeyboardActions.Default, placeholder: String? = null, minLines: Int = 1,
                textStyle: androidx.compose.ui.text.TextStyle = LocalTextStyle.current) {
    OutlinedTextField(value, onChange, modifier.fillMaxWidth(), label = { Text(label) }, placeholder = placeholder?.let { { Text(it) } },
        leadingIcon = leadingIcon?.let { { Icon(it, contentDescription = null) } }, isError = error != null, singleLine = singleLine, minLines = minLines,
        supportingText = (error ?: helper)?.let { msg -> { Text(msg) } }, shape = QnShapes.medium, textStyle = textStyle,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions)
}

/** Master-password style field (lock icon, show/hide toggle with a content description, IME Done when [onDone] is given). The trailing-lambda form is onChange. */
@Composable
fun PasswordField(label: String, value: String, modifier: Modifier = Modifier, onDone: (() -> Unit)? = null, error: String? = null, onChange: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(value, onChange, modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, shape = QnShapes.medium, isError = error != null,
        supportingText = error?.let { msg -> { Text(msg) } },
        leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        trailingIcon = { IconButton(onClick = { show = !show }) { Icon(if (show) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = if (show) "Hide password" else "Show password") } })
}

// ---------------------------------------------------------------- sections and settings rows

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(start = Space.x1, top = Space.x2).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

/** Grouped content: flat surface, hairline border, 12dp radius, no elevation. */
@Composable
fun QnSection(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.x2)) {
        if (title != null) SectionHeader(title)
        Surface(Modifier.fillMaxWidth(), shape = QnShapes.medium, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(content = content)
        }
    }
}

@Composable
private fun RowText(title: String, subtitle: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Whole row toggles (48dp+ target, switch role, state read by screen readers); the Switch itself is not separately focusable. */
@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, subtitle: String? = null) {
    val tick = rememberTick()
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = checked, role = Role.Switch, onValueChange = { tick(); onChange(it) }).padding(horizontal = Space.x4, vertical = Space.x2),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.x3)) {
        RowText(title, subtitle, Modifier.weight(1f)); Switch(checked = checked, onCheckedChange = null)
    }
}

/** Checkbox with its label as ONE toggleable target (>= 48dp); state and role are exposed to screen readers. */
@Composable
fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val tick = rememberTick()
    Row(modifier.fillMaxWidth().heightIn(min = Space.touch).toggleable(value = checked, role = Role.Checkbox, onValueChange = { tick(); onChange(it) }),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, Modifier.padding(horizontal = Space.x3)); Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Dropdown choice row: shows the current value; options appear in a menu anchored to the row. */
@Composable
fun ChoiceRow(title: String, current: Int, options: List<Pair<Int, String>>, onPick: (Int) -> Unit, modifier: Modifier = Modifier, subtitle: String? = null) {
    var open by remember { mutableStateOf(false) }
    val currentLabel = options.firstOrNull { it.first == current }?.second ?: "$current"
    Box(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.DropdownList, onClickLabel = "Change") { open = true }.padding(horizontal = Space.x4, vertical = Space.x2),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.x3)) {
            RowText(title, subtitle, Modifier.weight(1f))
            Text(currentLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Default.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { (v, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { open = false; onPick(v) },
                trailingIcon = { if (v == current) Icon(Icons.Default.Check, contentDescription = "Selected") }) }
        }
    }
}

/** Navigates somewhere: icon, title, optional subtitle, chevron. */
@Composable
fun NavRow(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, subtitle: String? = null, icon: ImageVector? = null) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = Space.x4, vertical = Space.x2),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.x3)) {
        if (icon != null) Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        RowText(title, subtitle, Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Static label/value line (About, diagnostics). Merged into one node for screen readers. */
@Composable
fun InfoRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = Space.x4, vertical = Space.x2), horizontalArrangement = Arrangement.spacedBy(Space.x3)) {
        Text(label, Modifier.weight(0.42f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable fun RowDivider() = HorizontalDivider(Modifier.padding(start = Space.x4), color = MaterialTheme.colorScheme.outlineVariant)

// ---------------------------------------------------------------- states

@Composable
fun EmptyState(icon: ImageVector, title: String, message: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxSize().padding(Space.x8), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(Space.x4))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.x1))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) { Spacer(Modifier.height(Space.x5)); action() }
    }
}

@Composable
fun LoadingState(label: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(); Spacer(Modifier.height(Space.x4)); Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

enum class StatusKind { Info, Success, Warning, Error }

/** Inline status message. Kind is conveyed by icon AND a spoken prefix ("Error: ..."), not by colour alone. */
@Composable
fun StatusBanner(kind: StatusKind, text: String, modifier: Modifier = Modifier) {
    val x = MaterialTheme.extra; val cs = MaterialTheme.colorScheme
    val (bg, fg, icon, word) = when (kind) {
        StatusKind.Info -> Quad(x.infoContainer, x.onInfoContainer, Icons.Default.Info, "Info")
        StatusKind.Success -> Quad(x.successContainer, x.onSuccessContainer, Icons.Default.CheckCircle, "Success")
        StatusKind.Warning -> Quad(x.warningContainer, x.onWarningContainer, Icons.Default.Warning, "Warning")
        StatusKind.Error -> Quad(cs.errorContainer, cs.onErrorContainer, Icons.Default.Error, "Error")
    }
    Surface(modifier.fillMaxWidth(), shape = QnShapes.medium, color = bg, contentColor = fg) {
        Row(Modifier.padding(Space.x3).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(Space.x3), verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = word, Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@Composable
fun ConfirmDialog(title: String, text: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit, dismissLabel: String = "Cancel", destructive: Boolean = false) {
    AlertDialog(onDismissRequest = onDismiss, shape = QnShapes.large, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm, colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors()) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel) } })
}
