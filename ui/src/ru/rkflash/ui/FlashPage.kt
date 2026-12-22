package ru.rkflash.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.rkflash.core.*

@Composable
fun FlashPage(state: AppState) = Screen("Прошивка устройства") {
    DeviceCard(state)
    FirmwareCard(state)
    Panel {
        Toggle("Перезагрузить после прошивки", "Устройство сразу запустится с новой системой", state.reboot, state::setRebootPref)
        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Toggle("Проверить запись", "Прочитать данные обратно и сравнить. Займёт примерно вдвое больше времени", state.verify, state::setVerifyPref)
    }
    var ask by remember { mutableStateOf(false) }
    val problem = readiness(state)
    MainButton("Прошить", problem == null, modifier = Modifier.fillMaxWidth().height(56.dp), icon = Ico.bolt) { ask = true }
    if (problem != null) Muted(problem, Modifier.fillMaxWidth().wrapContentWidth())
    if (ask) Confirm(
        "Прошить ${state.device?.let(::deviceTitle) ?: "устройство"}?",
        (if (state.checksum == Checksum.Bad) "Внимание: файл повреждён, контрольная сумма не совпала. После такой прошивки устройство может не включиться.\n\n" else "") +
            "Система и данные на устройстве будут заменены содержимым файла «${state.firmware?.fileName}». Не отключайте кабель до конца прошивки.",
        "Прошить", state.checksum == Checksum.Bad, { ask = false }) { state.flash() }
}

/** Почему прошивать пока нельзя; null — всё готово. */
private fun readiness(s: AppState): String? {
    val d = s.device; val fw = s.firmware
    return when {
        d == null && fw == null -> "Подключите устройство и выберите файл прошивки"
        d == null -> "Подключите устройство"
        d.blocker != null -> "Сначала разрешите доступ к устройству"
        !d.flashable -> "Переведите устройство в режим прошивки"
        fw == null -> "Выберите файл прошивки"
        Chips.mismatch(fw.chip, d.pid) -> "Эта прошивка не подходит к подключённому устройству"
        else -> null
    }
}

@Composable
fun DeviceCard(state: AppState) = Panel {
    val d = state.device; val x = LocalExtra.current
    var help by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        when {
            d == null -> Badge(Ico.usb, MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
            d.flashable && d.blocker == null -> Badge(Ico.chip, x.ok, x.okSoft)
            else -> Badge(Ico.chip, x.warn, x.warnSoft)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(d?.let(::deviceTitle) ?: "Устройство не подключено", style = MaterialTheme.typography.titleMedium)
            Muted(when {
                d == null -> "Подключите его к USB в режиме прошивки"
                d.blocker == Blocker.NO_DRIVER -> "Найдено, но для него не установлен драйвер"
                d.blocker == Blocker.NO_PERMISSION -> "Найдено, но нет разрешения на доступ к нему"
                d.mode == DeviceMode.ANDROID -> "Система загружена. Для прошивки нужен режим Loader"
                d.mode == DeviceMode.UNKNOWN -> "Не удалось определить режим, переподключите кабель"
                else -> "Режим ${d.mode.title}, готово к прошивке"
            })
        }
    }
    if (state.devices.size > 1) FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        state.devices.forEachIndexed { i, it -> FilterChip(it == d, { state.choose(it) }, { Text("${i + 1}. ${deviceTitle(it)}, ${it.mode.title}") }) }
    }
    state.working?.let { Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Muted(it) } }
    if (state.working == null && d?.blocker != null) MainButton(state.platform.fixLabel(d), modifier = Modifier.padding(top = 14.dp)) { state.fixAccess(d) }
    if (state.working == null && d?.mode == DeviceMode.ANDROID && state.platform.canRebootToLoader) MainButton("Перевести в режим прошивки", modifier = Modifier.padding(top = 14.dp)) { state.rebootToLoader(d) }
    if (d == null || !d.flashable) {
        Row(Modifier.padding(top = 10.dp).clip(MaterialTheme.shapes.small).clickable(role = Role.Button) { help = !help }.padding(vertical = 8.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Как войти в режим прошивки", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Icon(Ico.down, null, Modifier.padding(start = 4.dp).size(18.dp), MaterialTheme.colorScheme.primary)
        }
        AnimatedVisibility(help) {
            Column(Modifier.padding(start = 4.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HelpItem("Loader", "Отключите питание. Удерживая кнопку Recovery (на планшетах — «Громкость +»), подключите USB-кабель и отпустите кнопку через 3 секунды.")
                HelpItem("Maskrom", "Если устройство не загружается: отключите питание, удерживайте кнопку Maskrom (или замкните одноимённые контакты на плате) и подключите USB-кабель.")
                if (state.platform.isAndroid) Muted("Планшет должен поддерживать USB OTG. Прошиваемое устройство лучше питать от его собственного блока.")
                else Muted("Нужен кабель с передачей данных, подключённый к порту OTG устройства. По возможности не используйте USB-хаб.")
            }
        }
    }
}

@Composable
private fun HelpItem(title: String, text: String) = Column { Text(title, style = MaterialTheme.typography.labelLarge); Muted(text) }

@Composable
private fun FirmwareCard(state: AppState) = Panel {
    val fw = state.firmware; val x = LocalExtra.current; val d = state.device
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (fw == null) Badge(Ico.file, MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant) else Badge(Ico.file, MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(fw?.fileName ?: "Файл прошивки не выбран", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Muted(when { state.opening -> "Открываю файл…"; fw == null -> if (state.platform.canDrop) "Выберите update.img или перетащите его в окно" else "Выберите файл update.img"
                else -> listOf(Chips.title(fw.chip), "версия ${fw.version}", fw.built.substringBefore(' '), sizeText(fw.fileSize)).filter { it.isNotEmpty() }.joinToString("  ·  ") })
        }
        if (!LocalCompact.current) { Spacer(Modifier.width(12.dp)); PickButton(state) }
    }
    if (LocalCompact.current) { Spacer(Modifier.height(14.dp)); PickButton(state, Modifier.fillMaxWidth()) }
    if (fw == null) return@Panel
    if (d != null && Chips.mismatch(fw.chip, d.pid)) Note("Прошивка для ${Chips.title(fw.chip)}, а подключён ${d.chip}. Выберите другой файл.", MaterialTheme.colorScheme.error, x.badSoft, modifier = Modifier.padding(top = 14.dp))
    when (val c = state.checksum) {
        is Checksum.Running -> Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            LinearProgressIndicator({ c.done }, Modifier.width(120.dp), strokeCap = StrokeCap.Round); Spacer(Modifier.width(12.dp)); Muted("Проверяю целостность файла. Прошивать можно, не дожидаясь")
        }
        Checksum.Ok -> Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Ico.check, null, Modifier.size(18.dp), x.ok); Spacer(Modifier.width(8.dp)); Muted("Файл цел, контрольная сумма совпала") }
        Checksum.Bad -> Note("Файл повреждён: контрольная сумма не совпала. Скачайте прошивку заново.", MaterialTheme.colorScheme.error, x.badSoft, modifier = Modifier.padding(top = 14.dp))
        else -> {}
    }
}

@Composable
private fun PickButton(state: AppState, modifier: Modifier = Modifier) = SideButton(if (state.firmware == null) "Выбрать файл" else "Заменить", !state.opening, modifier = modifier) { state.pickFirmware() }

fun timeText(s: Long) = if (s >= 60) "${s / 60} мин ${s % 60} с" else "$s с"

@Composable
fun JobPage(state: AppState, job: JobUi) = Screen(null) {
    Spacer(Modifier.height(if (LocalCompact.current) 8.dp else 40.dp))
    val r = job.result; val x = LocalExtra.current
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
        if (r == null) {
            Text(job.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            if (job.steps.isNotEmpty()) Steps(job)
            Panel {
                val known = job.total > 0
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(if (known) "${(job.fraction * 100).toInt()}%" else "…", Modifier.weight(1f), style = TextStyle(fontSize = 48.sp, lineHeight = 52.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"))
                    job.etaSeconds?.takeIf { it > 0 }?.let { Muted("осталось ${timeText(it)}", Modifier.padding(bottom = 8.dp)) }
                }
                Spacer(Modifier.height(12.dp))
                val bar = Modifier.fillMaxWidth().height(8.dp)
                if (known) LinearProgressIndicator({ job.fraction }, bar, strokeCap = StrokeCap.Round, drawStopIndicator = {}) else LinearProgressIndicator(bar, strokeCap = StrokeCap.Round)
                Spacer(Modifier.height(12.dp))
                Row {
                    Muted(listOf(job.stage.title, job.item).filter { it.isNotEmpty() }.joinToString(": "), Modifier.weight(1f))
                    if (job.total > 1_000_000) Muted("${sizeText(job.done)} из ${sizeText(job.total)}" + if (job.speed > 0) "  ·  ${sizeText(job.speed)}/с" else "")
                }
            }
            if (job.kind == JobUi.Kind.FLASH) Muted("Не отключайте кабель и питание устройства")
            var ask by remember { mutableStateOf(false) }
            SideButton(if (job.cancelling) "Останавливаю…" else "Остановить", !job.cancelling) { if (job.kind == JobUi.Kind.FLASH) ask = true else state.cancel() }
            if (ask) Confirm("Остановить прошивку?", "Устройство не запустится, пока прошивка не будет записана полностью. Её можно будет начать заново.", "Остановить", true, { ask = false }) { state.cancel() }
        } else {
            when (r) {
                is JobUi.Result.Ok -> { Badge(Ico.check, x.ok, x.okSoft, 88.dp); Text("Готово", style = MaterialTheme.typography.headlineMedium); Muted(r.text + if (job.elapsed > 1) ". Заняло ${timeText(job.elapsed)}" else "") }
                is JobUi.Result.Failed -> {
                    Badge(Ico.close, MaterialTheme.colorScheme.error, x.badSoft, 88.dp)
                    Text(r.message, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                    r.hint?.let { Text(it, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                JobUi.Result.Cancelled -> { Badge(Ico.close, x.warn, x.warnSoft, 88.dp); Text("Остановлено", style = MaterialTheme.typography.headlineMedium); if (job.kind == JobUi.Kind.FLASH) Muted("Прошивка записана не полностью. Начните её заново.") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MainButton(if (r is JobUi.Result.Ok) "Закрыть" else "Вернуться") { state.closeJob() }
                if (r is JobUi.Result.Failed) SideButton("Открыть журнал", modifier = Modifier.heightIn(min = 48.dp)) { state.page = Page.LOG }
            }
        }
    }
}

@Composable
private fun Steps(job: JobUi) = FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val now = job.steps.indexOf(job.stage)
    job.steps.forEachIndexed { i, s ->
        val done = i < now; val on = i == now
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(if (done) LocalExtra.current.okSoft else if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
                if (done) Icon(Ico.check, null, Modifier.size(14.dp), LocalExtra.current.ok)
                else Text("${i + 1}", color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold))
            }
            Spacer(Modifier.width(7.dp))
            Text(s.title, color = if (on) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant, style = if (on) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium)
        }
    }
}
