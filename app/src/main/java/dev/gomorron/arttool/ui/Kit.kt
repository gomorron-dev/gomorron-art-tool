package dev.gomorron.arttool.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/* The look borrows from a cutting mat: deep green surface, printed grid, yellow markings, paper on top. */
val Mat = Color(0xFF0F2B2A)
val MatLine = Color(0xFF1C4240)
val Paper = Color(0xFFF4F7F2)
val Mark = Color(0xFFF5C84B)

private val colors = darkColorScheme(
    primary = Mark, onPrimary = Color(0xFF2A2000),
    primaryContainer = Color(0xFF4A3E12), onPrimaryContainer = Color(0xFFFFE9A8),
    secondary = Color(0xFF9FD3C7), onSecondary = Color(0xFF07302A),
    secondaryContainer = Color(0xFF2B5A54), onSecondaryContainer = Color(0xFFDDF3EC),
    background = Mat, onBackground = Paper,
    surface = Color(0xFF143533), onSurface = Paper,
    surfaceVariant = Color(0xFF1F4845), onSurfaceVariant = Color(0xFFB9CFC9),
    surfaceContainerLowest = Mat, surfaceContainerLow = Color(0xFF163937), surfaceContainer = Color(0xFF183D3A),
    surfaceContainerHigh = Color(0xFF1C4441), surfaceContainerHighest = Color(0xFF224C49),
    outline = Color(0xFF7FA19A), outlineVariant = Color(0xFF35605B),
    error = Color(0xFFFFB4A2), onError = Color(0xFF561F10),
)

@Composable
fun ArtTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = colors,
    shapes = Shapes(small = RoundedCornerShape(6.dp), medium = RoundedCornerShape(10.dp), large = RoundedCornerShape(14.dp), extraLarge = RoundedCornerShape(18.dp)),
    content = content,
)

fun Modifier.mat() = background(Mat).drawBehind {
    val step = 24.dp.toPx()
    var i = 0
    while (i * step < maxOf(size.width, size.height)) {
        val w = if (i % 5 == 0) 1.5f else 0.6f
        drawLine(MatLine, Offset(i * step, 0f), Offset(i * step, size.height), w)
        drawLine(MatLine, Offset(0f, i * step), Offset(size.width, i * step), w)
        i++
    }
}

@Composable
fun Body(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, modifier, color = color, style = MaterialTheme.typography.bodyMedium)

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

@Composable
fun SliderRow(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String,
    enabled: Boolean = true, steps: Int = 0, onChange: (Float) -> Unit,
) = Column(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.45f)) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(shown, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
    Slider(
        value.coerceIn(range.start, range.endInclusive), onChange, enabled = enabled, valueRange = range, steps = steps,
        modifier = Modifier.semantics { contentDescription = label; stateDescription = shown },
    )
}

@Composable
fun SwitchRow(label: String, checked: Boolean, help: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).alpha(if (enabled) 1f else 0.45f)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        if (help != null) Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(checked, null, enabled = enabled)
}

@Composable
fun <T> Chips(options: List<Pair<T, String>>, selected: T?, enabled: Boolean = true, onPick: (T) -> Unit) =
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        for ((v, label) in options) FilterChip(v == selected, { onPick(v) }, { Text(label) }, enabled = enabled)
    }

@Composable
fun IconAction(icon: ImageVector, label: String, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) =
    IconButton(onClick, enabled = enabled) { Icon(icon, label, tint = if (enabled) tint else tint.copy(alpha = 0.35f)) }

/** An icon with its name underneath, for actions that would be a guess as a bare icon. */
@Composable
fun Tool(icon: ImageVector, label: String, modifier: Modifier = Modifier, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = Column(
    modifier.clip(RoundedCornerShape(10.dp))
        .background(if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .alpha(if (enabled) 1f else 0.4f)
        .clickable(enabled, role = Role.Button, onClick = onClick)
        .semantics { if (active) stateDescription = "On" }
        .heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 6.dp),
    Arrangement.Center, Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(22.dp))
    Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
}

@Composable
fun Swatches(options: List<Pair<Int, String>>, selected: Int, onPick: (Int) -> Unit) =
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
        for ((c, name) in options) Box(
            Modifier.size(48.dp).selectable(c == selected, role = Role.RadioButton) { onPick(c) }.semantics { contentDescription = name },
            Alignment.Center,
        ) {
            val on = c == selected
            Box(
                Modifier.size(if (on) 38.dp else 32.dp).border(if (on) 3.dp else 1.dp, if (on) Mark else MaterialTheme.colorScheme.outline, CircleShape)
                    .padding(if (on) 5.dp else 1.dp).background(if (c == 0) Color.Transparent else Color(c), CircleShape),
                Alignment.Center,
            ) { if (c == 0) Text("Off", style = MaterialTheme.typography.labelSmall) }
        }
    }

val INKS = listOf(
    0xFF101418.toInt() to "Black", 0xFFFFFFFF.toInt() to "White", 0xFF1E88E5.toInt() to "Blue", 0xFFE53935.toInt() to "Red",
    0xFF00C853.toInt() to "Green", 0xFFFF4FD8.toInt() to "Pink", 0xFFFF8F00.toInt() to "Orange",
)

fun percent(v: Float) = "${Math.round(v * 100)}%"
fun signed(v: Float) = Math.round(v * 100).let { if (it > 0) "+$it" else "$it" }
