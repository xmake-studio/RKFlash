package ru.rkflash.core

/** Список разделов оригинальной программы RKDevTool (config.cfg). */
object ToolConfig {
    class Row(val name: String, val path: String, val lba: Long, val selected: Boolean)

    fun parse(d: ByteArray): List<Row> {
        if (d.size < 29 || d.ascii(0, 3) != "CFG") throw RkException("Это не файл настроек RKDevTool")
        val count = d.u8(22); val at = d.u32le(23).toInt(); val step = d.u16le(27)
        if (step < 610 || at < 0 || at + count.toLong() * step > d.size) throw RkException("Файл настроек повреждён")
        return List(count) { i ->
            val o = at + i * step
            Row(d.utf16(o + 2, 40), d.utf16(o + 82, 260), d.u32le(o + 602), d.u32le(o + 606) != 0L)
        }
    }
}
