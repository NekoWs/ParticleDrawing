package work.nekow.particledrawing.core.client

/** 记录最近一次有效使用，容量按 4 字节计。小缓冲只在闲置时回收。 */
internal class SceneBufferUsage {
    private var lastUse = 0L

    fun record(words: Long, capacity: Long, frame: Long = TextureCache.renderFrameSequence()) {
        if (capacity <= SMALL_WORDS || words >= capacity / 4) lastUse = frame
    }

    fun expired(frame: Long): Boolean = frame - lastUse >= RETAIN_FRAMES

    companion object {
        const val SMALL_WORDS = 1024 * 1024 / Int.SIZE_BYTES
        const val RETAIN_FRAMES = 120
    }
}
