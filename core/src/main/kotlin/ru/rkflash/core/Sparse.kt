package ru.rkflash.core

/** Разреженный образ Android (sparse): хранит только занятые блоки. */
class Sparse private constructor(private val src: Source, private val blockSize: Int, private val totalBlocks: Long, private val chunks: List<Chunk>) {
    private class Chunk(val type: Int, val block: Long, val blocks: Long, val data: Long, val fill: ByteArray?)

    val expandedSize get() = totalBlocks * blockSize
    /** Сколько байт реально попадёт на устройство. */
    fun payload(zeroHoles: Boolean) = chunks.filter { zeroHoles || it.type != HOLE }.sumOf { it.blocks * blockSize }

    /** Вызывает [sink] для каждого участка: позиция в развёрнутом образе и буфер с данными. */
    fun forEach(chunkBytes: Int, zeroHoles: Boolean, sink: (pos: Long, buf: ByteArray, len: Int) -> Unit) {
        val buf = ByteArray(chunkBytes)
        for (c in chunks) {
            if (c.type == HOLE && !zeroHoles) continue
            val total = c.blocks * blockSize
            if (c.type != RAW) { val f = c.fill ?: ByteArray(4); for (i in buf.indices) buf[i] = f[i and 3] }
            var done = 0L
            while (done < total) {
                val n = minOf(buf.size.toLong(), total - done).toInt()
                if (c.type == RAW) src.read(c.data + done, buf, 0, n)
                sink(c.block * blockSize + done, buf, n)
                done += n
            }
        }
    }

    companion object {
        private const val RAW = 0xCAC1; private const val FILL = 0xCAC2; private const val HOLE = 0xCAC3; private const val CRC = 0xCAC4

        fun open(src: Source): Sparse? {
            if (src.size < 28) return null
            val h = src.bytes(0, 28)
            if (h.u32le(0) != 0xED26FF3AL) return null
            fun bad(): Nothing = throw RkException("Образ «${src.name}» повреждён", "Скачайте прошивку заново.")
            val headSize = h.u16le(8); val chunkHead = h.u16le(10); val bs = h.u32le(12); val total = h.u32le(16); val n = h.u32le(20)
            if (headSize < 28 || chunkHead < 12 || bs !in 512..(1L shl 20) || bs % SECTOR != 0L) bad()
            var at = headSize.toLong(); var block = 0L
            val list = ArrayList<Chunk>()
            for (i in 0 until n) {
                if (at + chunkHead > src.size) bad()
                val c = src.bytes(at, chunkHead)
                val type = c.u16le(0); val blocks = c.u32le(4); val size = c.u32le(8)
                val data = at + chunkHead; val body = size - chunkHead
                if (size < chunkHead || at + size > src.size) bad()
                when (type) {
                    RAW -> { if (body != blocks * bs) bad(); list += Chunk(type, block, blocks, data, null) }
                    FILL -> { if (body < 4) bad(); list += Chunk(type, block, blocks, data, src.bytes(data, 4)) }
                    HOLE -> list += Chunk(type, block, blocks, data, null)
                    CRC -> {}
                    else -> bad()
                }
                if (type != CRC) block += blocks
                if (block > total) bad()
                at += size
            }
            return Sparse(src, bs.toInt(), total, list)
        }
    }
}
