package ru.rkflash.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

val LocalCompact = staticCompositionLocalOf { false }

private fun icon(p: Page) = when (p) { Page.FLASH -> Ico.bolt; Page.PARTS -> Ico.parts; Page.TOOLS -> Ico.tools; Page.LOG -> Ico.log }

@Composable
fun App(state: AppState) = RkTheme(state.dark) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val compact = maxWidth < 720.dp
        CompositionLocalProvider(LocalCompact provides compact) {
            if (compact) Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { Content(state) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(4.dp)) { Page.entries.forEach { TabItem(state, it, Modifier.weight(1f)) } }
            } else Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(212.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface).padding(12.dp)) {
                    Text("RKFlash", Modifier.padding(start = 12.dp, top = 12.dp, bottom = 20.dp), style = MaterialTheme.typography.titleLarge)
                    Page.entries.forEach { RailItem(state, it); Spacer(Modifier.height(4.dp)) }
                    Spacer(Modifier.weight(1f))
                    DeviceLine(state)
                    ThemeSwitch(state)
                }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Content(state)
            }
        }
        state.message?.let { (m, h) ->
            AlertDialog({ state.message = null }, confirmButton = { MainButton("Понятно") { state.message = null } }, title = { Text(m, style = MaterialTheme.typography.titleLarge) },
                text = h?.let { { SelectionContainer { Text(it, style = MaterialTheme.typography.bodyLarge) } } }, shape = MaterialTheme.shapes.large)
        }
    }
}

@Composable
private fun RailItem(state: AppState, p: Page) {
    val on = state.page == p
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
        .clickable(role = Role.Tab) { state.page = p }.padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        val c = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
        Icon(icon(p), null, Modifier.size(20.dp), c); Spacer(Modifier.width(12.dp)); Text(p.title, color = c, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun TabItem(state: AppState, p: Page, modifier: Modifier) {
    val c = if (state.page == p) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Tab) { state.page = p }.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon(p), null, Modifier.size(22.dp), c); Text(p.title, color = c, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DeviceLine(state: AppState) {
    val d = state.device
    val color = when { d == null -> MaterialTheme.colorScheme.outline; d.blocker != null || !d.flashable -> LocalExtra.current.warn; else -> LocalExtra.current.ok }
    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color)); Spacer(Modifier.width(10.dp))
        Column { Text(d?.let(::deviceTitle) ?: "Нет устройства", style = MaterialTheme.typography.labelLarge); if (d != null) Muted(d.mode.title) }
    }
}

@Composable
private fun ThemeSwitch(state: AppState) {
    val dark = state.dark ?: isSystemInDarkTheme()
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { state.setDarkPref(!dark) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (dark) Ico.sun else Ico.moon, null, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(12.dp)); Muted(if (dark) "Светлая тема" else "Тёмная тема")
    }
}

@Composable
private fun Content(state: AppState) {
    val job = state.job
    // Ход операции виден с любой вкладки, кроме журнала: его удобно смотреть во время прошивки.
    if (job != null && state.page != Page.LOG) JobPage(state, job)
    else when (state.page) { Page.FLASH -> FlashPage(state); Page.PARTS -> PartsPage(state); Page.TOOLS -> ToolsPage(state); Page.LOG -> LogPage(state) }
}

/** Прокручиваемая страница с колонкой удобной ширины. */
@Composable
fun Screen(title: String?, wide: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val pad = if (LocalCompact.current) 16.dp else 32.dp
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = if (wide) 980.dp else 720.dp).fillMaxWidth().padding(pad), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (title != null) Text(title, Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.headlineMedium)
            content()
        }
    }
}

@Composable
private fun LogPage(state: AppState) {
    val list = rememberLazyListState()
    LaunchedEffect(state.log.size) { if (state.log.isNotEmpty()) list.scrollToItem(state.log.size - 1) }
    Column(Modifier.fillMaxSize().padding(if (LocalCompact.current) 16.dp else 32.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Журнал", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            SideButton("Сохранить в файл", state.log.isNotEmpty()) { state.saveLog() }
        }
        Spacer(Modifier.height(16.dp))
        Surface(Modifier.fillMaxSize(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            if (state.log.isEmpty()) Box(Modifier.fillMaxSize(), Alignment.Center) { Muted("Здесь появятся действия программы и ответы устройства") }
            else SelectionContainer {
                LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(16.dp)) {
                    itemsIndexed(state.log) { _, l ->
                        Text(l, color = if ("Ошибка" in l || "НЕ совпала" in l) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
