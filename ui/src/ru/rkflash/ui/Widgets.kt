package ru.rkflash.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Контурные значки 24×24. */
object Ico {
    private fun of(vararg d: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        d.forEach { addPath(addPathNodes(it), stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) }
    }.build()
    val bolt = of("M13 3 L5 13.5 H11 L10 21 L19 10 H12.5 Z")
    val parts = of("M4 5 H20 V9 H4 Z", "M4 11 H20 V15 H4 Z", "M4 17 H20 V20 H4 Z")
    val tools = of("M4 7 H13", "M19 7 H20", "M16 4.8 V9.2", "M4 17 H7", "M13 17 H20", "M10 14.8 V19.2")
    val log = of("M6 3.5 H15 L19 7.5 V20.5 H6 Z", "M9 11 H15.5", "M9 14.5 H15.5", "M9 7.5 H11.5")
    val usb = of("M8 9 V4 H16 V9", "M6 9 H18 V14 A6 6 0 0 1 6 14 Z", "M12 20 V22", "M10.5 6.3 V6.4", "M13.5 6.3 V6.4")
    val chip = of("M7 7 H17 V17 H7 Z", "M10 4 V7", "M14 4 V7", "M10 17 V20", "M14 17 V20", "M4 10 H7", "M4 14 H7", "M17 10 H20", "M17 14 H20")
    val file = of("M6 3.5 H14 L18.5 8 V20.5 H6 Z", "M14 3.5 V8 H18.5")
    val check = of("M5 12.5 L10 17.5 L19.5 7")
    val close = of("M6 6 L18 18", "M18 6 L6 18")
    val warn = of("M12 4 L21 19.5 H3 Z", "M12 10 V14", "M12 16.8 V16.9")
    val moon = of("M20 14.5 A8.5 8.5 0 1 1 9.5 4 A7 7 0 0 0 20 14.5 Z")
    val sun = of("M12 8 A4 4 0 1 1 11.99 8 Z", "M12 2.5 V4", "M12 20 V21.5", "M2.5 12 H4", "M20 12 H21.5", "M5.3 5.3 L6.3 6.3", "M17.7 17.7 L18.7 18.7", "M5.3 18.7 L6.3 17.7", "M17.7 6.3 L18.7 5.3")
    val down = of("M6 9.5 L12 15.5 L18 9.5")
    val more = of("M12 5.5 V5.6", "M12 12 V12.1", "M12 18.5 V18.6")
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(20.dp), content = content)
    }

@Composable
fun Badge(icon: ImageVector, tint: Color, back: Color, size: Dp = 44.dp) =
    Box(Modifier.size(size).clip(CircleShape).background(back), Alignment.Center) { Icon(icon, null, Modifier.size(size * 0.52f), tint) }

@Composable
fun Note(text: String, tint: Color, back: Color, icon: ImageVector = Ico.warn, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(back).padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, Modifier.padding(top = 1.dp).size(18.dp), tint); Spacer(Modifier.width(10.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
    }

@Composable
fun Muted(text: String, modifier: Modifier = Modifier) = Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
fun Toggle(title: String, note: String, value: Boolean, set: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(role = Role.Switch) { set(!value) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.bodyLarge); Muted(note) }
        Spacer(Modifier.width(16.dp)); Switch(value, null)
    }

@Composable
fun MainButton(text: String, enabled: Boolean = true, danger: Boolean = false, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = 48.dp), enabled, MaterialTheme.shapes.medium,
        if (danger) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) {
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text)
    }

@Composable
fun SideButton(text: String, enabled: Boolean = true, danger: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) =
    OutlinedButton(onClick, modifier.heightIn(min = 44.dp), enabled, MaterialTheme.shapes.medium, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = if (enabled) 1f else 0.5f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)) { Text(text) }

@Composable
fun Confirm(title: String, text: String, yes: String, danger: Boolean, close: () -> Unit, onYes: () -> Unit) =
    AlertDialog(close, confirmButton = { MainButton(yes, danger = danger) { close(); onYes() } }, dismissButton = { TextButton(close, Modifier.heightIn(min = 48.dp)) { Text("Отмена") } },
        title = { Text(title, style = MaterialTheme.typography.titleLarge) }, text = { Text(text, style = MaterialTheme.typography.bodyLarge) }, shape = MaterialTheme.shapes.large)
