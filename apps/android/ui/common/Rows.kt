package moe.dov.telesim.phonecontrol

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.shapes.RoundedRectangle
import moe.dov.telesim.R

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 4.dp, top = 28.dp, bottom = 10.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Rows that belong together, with a hairline between them that starts where their text does. */
@Composable
internal fun Group(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    lineStart: Dp = 54.dp,
    lines: Boolean = true,
    content: @Composable () -> Unit,
) {
    val line = MaterialTheme.colorScheme.outlineVariant
    var breaks by remember { mutableStateOf(intArrayOf()) }
    Layout(
        content,
        modifier.fillMaxWidth().clip(CardShape).background(color).drawWithContent {
            drawContent()
            if (lines)
                for (y in breaks) drawLine(
                    line,
                    Offset(lineStart.toPx(), y.toFloat()),
                    Offset(size.width, y.toFloat()),
                    1.dp.toPx(),
                )
        },
    ) { rows, constraints ->
        val placed = rows.map { it.measure(constraints.copy(minHeight = 0)) }
        val tops = IntArray(placed.size)
        var height = 0
        placed.forEachIndexed { index, row ->
            tops[index] = height
            height += row.height
        }
        val next = tops.filterIndexed { i, y -> y > 0 && placed[i].height > 0 }.toIntArray()
        if (!next.contentEquals(breaks)) breaks = next
        layout(constraints.maxWidth, height) {
            placed.forEachIndexed { index, row -> row.placeRelative(0, tops[index]) }
        }
    }
}

/** One line of a [Group]: what it is on the left, how it stands on the right. */
@Composable
internal fun Entry(
    title: String,
    onClick: (() -> Unit)?,
    @DrawableRes icon: Int? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    value: String = "",
    valueColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    detail: String = "",
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null)
            Icon(
                painterResource(icon),
                null,
                Modifier.padding(end = 16.dp).size(22.dp),
                tint = iconTint,
            )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail.isNotEmpty())
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        if (value.isNotEmpty())
            Text(
                value,
                Modifier.padding(start = 12.dp).widthIn(max = 190.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = valueColor,
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        if (onClick != null)
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                null,
                Modifier.padding(start = 4.dp).size(20.dp),
                tint = MaterialTheme.colorScheme.outline,
            )
    }
}

@Composable
internal fun SwitchEntry(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    detail: String = "",
) {
    val interactions = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth()
            .toggleable(
                checked,
                interactionSource = interactions,
                indication = ripple(),
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onChange,
            )
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color =
                    if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (detail.isNotEmpty())
                Text(
                    detail,
                    Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        GlassSwitch(checked, enabled, interactions)
    }
}

@Composable
internal fun ChoiceEntry(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    detail: String = "",
) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected, enabled, Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color =
                    if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (detail.isNotEmpty())
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
    }
}

/** An explanation below a group or a control. */
@Composable
internal fun Note(text: String) {
    Text(
        text,
        Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

internal enum class Tone {
    PRIMARY,
    TONAL,
    DANGER,
}

/** A button that is part of the page rather than floating over it. */
@Composable
internal fun PlainButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.PRIMARY,
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Button(
        onClick,
        modifier.defaultMinSize(minHeight = 50.dp),
        enabled,
        shape = ControlShape,
        colors =
            when (tone) {
                Tone.PRIMARY -> ButtonDefaults.buttonColors()
                Tone.TONAL ->
                    ButtonDefaults.buttonColors(
                        containerColor = scheme.surfaceContainerHigh,
                        contentColor = scheme.onSurface,
                    )
                Tone.DANGER ->
                    ButtonDefaults.buttonColors(
                        containerColor = scheme.errorContainer,
                        contentColor = scheme.onErrorContainer,
                    )
            },
    ) {
        if (icon != null)
            Icon(painterResource(icon), null, Modifier.padding(end = 8.dp).size(20.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

/** A labelled text field. The label stays, the hint is an example. */
@Composable
internal fun Field(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    hint: String = "",
    problem: String = "",
    enabled: Boolean = true,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    onDone: KeyboardActionHandler? = null,
    input: InputTransformation? = null,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    Column(modifier) {
        Text(
            label,
            // The field itself carries the label for screen readers.
            Modifier.padding(start = 4.dp, bottom = 6.dp).clearAndSetSemantics {},
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Well(state, hint, label, enabled, problem, keyboard, onDone, input, style)
        if (problem.isNotEmpty())
            Text(
                problem,
                Modifier.padding(start = 4.dp, top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
    }
}

@Composable
private fun Well(
    state: TextFieldState,
    hint: String,
    description: String,
    enabled: Boolean,
    problem: String,
    keyboard: KeyboardOptions,
    onDone: KeyboardActionHandler?,
    input: InputTransformation?,
    style: TextStyle,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val scheme = MaterialTheme.colorScheme
    val ring =
        when {
            problem.isNotEmpty() -> scheme.error
            focused -> scheme.primary
            else -> Color.Transparent
        }
    val text = style.copy(color = scheme.onSurface)
    BasicTextField(
        state,
        Modifier.fillMaxWidth().semantics {
            contentDescription = description
            if (problem.isNotEmpty()) error(problem)
        },
        enabled = enabled,
        inputTransformation = input,
        textStyle = text,
        keyboardOptions = keyboard,
        onKeyboardAction = onDone,
        lineLimits = TextFieldLineLimits.SingleLine,
        interactionSource = interactions,
        cursorBrush = SolidColor(scheme.primary),
        decorator = { field ->
            Box(
                Modifier.fillMaxWidth()
                    .clip(FieldShape)
                    .background(scheme.surfaceContainerHigh)
                    .border(2.dp, ring, FieldShape)
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment =
                    if (style.textAlign == TextAlign.Center) Alignment.Center
                    else Alignment.CenterStart,
            ) {
                if (state.text.isEmpty())
                    Text(hint, style = text, color = scheme.onSurfaceVariant, maxLines = 1)
                field()
            }
        },
    )
}

private val FieldShape = RoundedRectangle(16.dp)

@Composable
internal fun SearchField(state: TextFieldState, hint: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    BasicTextField(
        state,
        modifier.fillMaxWidth().semantics { contentDescription = hint },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(scheme.primary),
        decorator = { field ->
            Row(
                Modifier.fillMaxWidth()
                    .clip(ControlShape)
                    .background(scheme.surfaceContainerHigh)
                    .heightIn(min = 48.dp)
                    .padding(start = 16.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(R.drawable.ic_search),
                    null,
                    Modifier.size(20.dp),
                    tint = scheme.onSurfaceVariant,
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.text.isEmpty())
                        Text(hint, color = scheme.onSurfaceVariant, style = LocalTextStyle.current)
                    field()
                }
                if (state.text.isNotEmpty())
                    Box(
                        Modifier.size(44.dp).clip(ControlShape).clickable(role = Role.Button) {
                            state.clearText()
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            "清空搜索",
                            Modifier.size(20.dp),
                            tint = scheme.onSurfaceVariant,
                        )
                    }
            }
        },
    )
}

private fun known(name: String, number: String) = name.isNotBlank() && name != number

/** Background and content of an avatar. The same person always has the same colours. */
@Composable
internal fun avatarColors(name: String, number: String): Pair<Color, Color> {
    val avatars = MaterialTheme.palette.avatars
    return if (known(name, number)) avatars[(name.hashCode() and 0x7fffffff) % avatars.size]
    else
        MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
}

/** The initial of a known contact, or a person for a bare number. */
@Composable
internal fun Avatar(name: String, number: String, size: Dp, modifier: Modifier = Modifier) {
    val (background, content) = avatarColors(name, number)
    Box(
        modifier.size(size).clip(ControlShape).background(background),
        contentAlignment = Alignment.Center,
    ) {
        if (known(name, number))
            Text(
                name.substring(0, name.offsetByCodePoints(0, 1)),
                color = content,
                style =
                    MaterialTheme.typography.titleMedium.copy(
                        fontSize = MaterialTheme.typography.titleMedium.fontSize * (size / 42.dp)
                    ),
            )
        else
            Icon(
                painterResource(R.drawable.ic_person),
                null,
                Modifier.size(size * 0.54f),
                tint = content,
            )
    }
}

/** An empty list says what will show up here, and offers the next step if there is one. */
@Composable
internal fun Empty(
    @DrawableRes icon: Int,
    title: String,
    text: String,
    action: String = "",
    onAction: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painterResource(icon),
            null,
            Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.outline,
        )
        Text(
            title,
            Modifier.padding(top = 16.dp),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            text,
            Modifier.padding(top = 4.dp).widthIn(max = 320.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (action.isNotEmpty())
            PlainButton(action, onAction, Modifier.padding(top = 20.dp), Tone.TONAL)
    }
}
