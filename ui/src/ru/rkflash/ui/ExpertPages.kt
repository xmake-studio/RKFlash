package ru.rkflash.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.rkflash.core.*

private class Ask(val title: String, val text: String, val yes: String, val action: () -> Unit)

/** Готово ли устройство к командам: чистому Maskrom сначала нужен загрузчик. */
private fun obstacle(s: AppState): String? {
    val d = s.device
    return when {
        d == null -> "Подключите устройство в режиме прошивки"
        d.blocker != null || !d.flashable -> "Устройство не готово: подробности на вкладке «Прошивка»"
        d.mode == DeviceMode.MASKROM && s.loader == null -> "В режиме Maskrom нужен загрузчик: откройте прошивку или выберите MiniLoaderAll.bin"
        else -> null
    }
}

@Composable
private fun LoaderPanel(state: AppState) = Panel {
    Text("Загрузчик", style = MaterialTheme.typography.titleMedium)
    val c = state.customLoader; val f = state.firmware?.loader
    Muted(when { c != null -> "${c.first}, ${Chips.title(c.second.chip)}, версия ${c.second.version}"; f != null -> "Из прошивки: ${Chips.title(f.chip)}, версия ${f.version}"; else -> "Не выбран. В режиме Loader не нужен, в режиме Maskrom обязателен" })
    Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
        SideButton("Выбрать файл") { state.pickLoader() }
        if (c != null) TextButton({ state.resetLoader() }, Modifier.heightIn(min = 44.dp)) { Text("Сбросить") }
    }
}

@Composable
fun PartsPage(state: AppState) = Screen("Разделы", wide = true) {
    var ask by remember { mutableStateOf<Ask?>(null) }
    var withLoader by remember { mutableStateOf(false) }
    var withTable by remember(state.rowsFrom) { mutableStateOf(false) }
    val block = obstacle(state)
    Muted("Запись, сохранение и очистка отдельных разделов. Для обычной прошивки эта вкладка не нужна.")
    Panel {
        Text(state.rowsFrom?.let { "Таблица разделов $it" } ?: "Откуда взять таблицу разделов", style = MaterialTheme.typography.titleMedium)
        FlowRow(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            SideButton("С устройства", block == null) { state.rowsFromDevice() }
            SideButton("Из прошивки", state.firmware != null) { state.rowsFromFirmware() }
            SideButton("Из файла") { state.rowsFromFile() }
            SideButton("Добавить строку") { state.addRow() }
        }
        if (block != null) Note(block, LocalExtra.current.warn, LocalExtra.current.warnSoft, modifier = Modifier.padding(top = 14.dp))
    }
    if (state.rows.isNotEmpty()) Panel {
        state.rows.forEachIndexed { i, r ->
            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            PartLine(state, r, block == null) { a -> ask = a }
        }
    }
    if (state.rows.isNotEmpty() || state.loader != null) {
        LoaderPanel(state)
        Panel {
            if (state.loader != null) Toggle("Обновить загрузчик", "Записать загрузчик в начало памяти", withLoader) { withLoader = it }
            if (state.layout != null) Toggle("Записать таблицу разделов", "Нужно, если меняется разметка. Данные перемещённых разделов станут недоступны", withTable) { withTable = it }
            Toggle("Проверить запись", "Прочитать данные обратно и сравнить", state.verify, state::setVerifyPref)
            val n = state.rows.count { it.selected && it.source != null }
            MainButton(if (n > 0) "Записать выбранные: $n" else "Записать", block == null && (n > 0 || withLoader || withTable), modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                val names = state.rows.filter { it.selected && it.source != null }.map { it.name } + listOfNotNull("загрузчик".takeIf { withLoader }, "таблица разделов".takeIf { withTable })
                ask = Ask("Записать на устройство?", "Будет заменено: ${names.joinToString(", ")}. Прежнее содержимое не сохранится.", "Записать") { state.writeRows(withLoader, withTable && state.layout != null) }
            }
        }
    }
    ask?.let { Confirm(it.title, it.text, it.yes, true, { ask = null }, it.action) }
}

@Composable
private fun PartLine(state: AppState, r: PartRow, ready: Boolean, ask: (Ask) -> Unit) {
    val size = r.sectors?.let { sizeText(it * SECTOR) } ?: "до конца памяти"
    @Composable fun Info(m: Modifier) = Column(m) {
        Text(r.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis); Muted(size)
    }
    @Composable fun Address(m: Modifier) = OutlinedTextField(r.address, { r.address = it }, m, singleLine = true, label = { Text("Сектор") }, isError = r.address.isNotEmpty() && r.lba == null, shape = MaterialTheme.shapes.medium, textStyle = MaterialTheme.typography.bodyMedium)
    @Composable fun Pick(m: Modifier) = TextButton({ state.pickImage(r) }, m) { Text(r.source?.let { "${it.name}, ${sizeText(it.size)}" } ?: "Выбрать образ", maxLines = 1, overflow = TextOverflow.MiddleEllipsis) }
    @Composable fun Menu() = Box {
        var open by remember { mutableStateOf(false) }
        IconButton({ open = true }) { Icon(Ico.more, "Действия с разделом ${r.name}", Modifier.size(20.dp)) }
        DropdownMenu(open, { open = false }) {
            val lba = r.lba
            DropdownMenuItem({ Text("Сохранить в файл") }, { open = false; if (lba != null) state.readPart(r.name, lba, r.sectors) }, enabled = ready && lba != null)
            DropdownMenuItem({ Text("Стереть раздел") }, { open = false; if (lba != null) ask(Ask("Стереть «${r.name}»?", "Все данные раздела ($size) будут удалены без возможности восстановления.", "Стереть") { state.erasePart(r.name, lba, r.sectors) }) }, enabled = ready && lba != null)
            DropdownMenuItem({ Text("Убрать из списка") }, { open = false; state.rows.remove(r) })
        }
    }
    if (LocalCompact.current) Column(Modifier.padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(r.selected, { r.selected = it }, enabled = r.source != null); Info(Modifier.weight(1f)); Menu() }
        Row(Modifier.padding(start = 48.dp), verticalAlignment = Alignment.CenterVertically) { Address(Modifier.width(140.dp)); Pick(Modifier.weight(1f)) }
    } else Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(r.selected, { r.selected = it }, enabled = r.source != null); Info(Modifier.weight(1f)); Address(Modifier.width(150.dp)); Spacer(Modifier.width(8.dp)); Pick(Modifier.width(280.dp)); Menu()
    }
}

@Composable
fun ToolsPage(state: AppState) = Screen("Инструменты") {
    var ask by remember { mutableStateOf<Ask?>(null) }
    val block = obstacle(state); val ready = block == null
    if (block != null) Note(block, LocalExtra.current.warn, LocalExtra.current.warnSoft)
    Panel {
        Text("Сведения об устройстве", style = MaterialTheme.typography.titleMedium)
        state.facts?.let { f ->
            SelectionContainer {
                Column(Modifier.padding(top = 10.dp), Arrangement.spacedBy(6.dp)) { f.rows.forEach { (k, v) -> Row { Muted(k, Modifier.width(130.dp)); Text(v, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium) } } }
            }
        } ?: Muted("Чип, тип и объём памяти. Заодно проверяется связь с устройством")
        SideButton("Прочитать", ready, modifier = Modifier.padding(top = 12.dp)) { state.readFacts() }
    }
    Panel {
        Text("Питание и режим", style = MaterialTheme.typography.titleMedium)
        FlowRow(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            SideButton("Перезагрузить", ready) { state.rebootDevice(Reset.NORMAL) }
            SideButton("Перейти в Maskrom", ready) { state.rebootDevice(Reset.MASKROM) }
            SideButton("Выключить", ready) { state.rebootDevice(Reset.POWER_OFF) }
        }
    }
    LoaderPanel(state)
    Panel {
        Text("Накопитель", style = MaterialTheme.typography.titleMedium)
        Muted("Если на плате несколько накопителей, выберите, с каким работать до перезагрузки")
        FlowRow(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            listOf(Storage.EMMC, Storage.SD, Storage.SPINOR, Storage.SPINAND, Storage.PCIE, Storage.SATA).forEach { SideButton(it.title, ready) { state.switchStorage(it) } }
        }
    }
    Panel {
        Text("Участок памяти", style = MaterialTheme.typography.titleMedium)
        Muted("Адрес и длина в секторах по 512 байт, можно в виде 0x4000")
        var from by remember { mutableStateOf("0x0") }; var count by remember { mutableStateOf("0x2000") }
        val a = parseNumber(from); val n = parseNumber(count)?.takeIf { it > 0 }
        Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(from, { from = it }, Modifier.weight(1f), label = { Text("Начальный сектор") }, singleLine = true, isError = a == null, shape = MaterialTheme.shapes.medium)
            OutlinedTextField(count, { count = it }, Modifier.weight(1f), label = { Text("Количество") }, singleLine = true, isError = n == null, shape = MaterialTheme.shapes.medium)
        }
        if (n != null) Muted("Объём: ${sizeText(n * SECTOR)}", Modifier.padding(top = 6.dp))
        FlowRow(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            SideButton("Сохранить в файл", ready && a != null && n != null) { state.readPart("sectors-$from", a!!, n) }
            SideButton("Стереть участок", ready && a != null && n != null, danger = true) { ask = Ask("Стереть участок памяти?", "$count секторов, начиная с $from (${sizeText(n!! * SECTOR)}). Восстановить данные будет нельзя.", "Стереть") { state.erasePart("участок $from", a!!, n) } }
        }
    }
    Panel {
        Text("Распаковать прошивку", style = MaterialTheme.typography.titleMedium)
        Muted(state.firmware?.let { "Сохранить образы разделов из «${it.fileName}» отдельными файлами" } ?: "Сначала откройте файл прошивки")
        SideButton("Выбрать папку", state.firmware != null, modifier = Modifier.padding(top = 12.dp)) { state.unpack() }
    }
    Panel {
        Text("Полная очистка", style = MaterialTheme.typography.titleMedium)
        Muted("Стирает всю память вместе с загрузчиком. После этого устройство можно только прошить заново через Maskrom")
        SideButton("Стереть всё", ready, danger = true, modifier = Modifier.padding(top = 12.dp)) {
            ask = Ask("Стереть всю память?", "Будут удалены система, данные пользователя и загрузчик. Устройство не включится, пока вы не прошьёте его заново.", "Стереть всё") { state.eraseAll() }
        }
    }
    ask?.let { Confirm(it.title, it.text, it.yes, true, { ask = null }, it.action) }
}
