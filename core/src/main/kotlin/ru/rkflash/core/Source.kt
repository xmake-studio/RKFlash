package ru.rkflash.core

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Файл с произвольным доступом. На ПК это обычный файл, на Android — документ из системного диалога. */
interface Source : Closeable {
    val name: String
    val size: Long
    /** Читает ровно [len] байт или бросает исключение. */
    fun read(pos: Long, buf: ByteArray, off: Int = 0, len: Int = buf.size)
    fun bytes(pos: Long, len: Int) = ByteArray(len).also { read(pos, it) }
    override fun close() {}
}

class ChannelSource(override val name: String, private val ch: FileChannel, private val owner: Closeable) : Source {
    override val size: Long = ch.size()
    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int) {
        if (pos < 0 || pos + len > size) throw RkException("Файл «$name» обрезан: данные за его концом", "Скачайте или скопируйте файл заново.")
        val b = ByteBuffer.wrap(buf, off, len)
        var p = pos
        while (b.hasRemaining()) {
            val n = ch.read(b, p)
            if (n <= 0) throw RkException("Не удалось прочитать файл «$name»")
            p += n
        }
    }
    override fun close() = owner.close()
}

fun fileSource(f: File): Source = FileInputStream(f).let { ChannelSource(f.name, it.channel, it) }

class BytesSource(override val name: String, private val data: ByteArray) : Source {
    override val size get() = data.size.toLong()
    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int) = System.arraycopy(data, pos.toInt(), buf, off, len)
}

/** Участок другого источника; сам источник не закрывает. */
class SliceSource(private val src: Source, private val start: Long, override val size: Long, override val name: String) : Source {
    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int) {
        require(pos >= 0 && pos + len <= size) { "чтение за пределами раздела $name" }
        src.read(start + pos, buf, off, len)
    }
}
