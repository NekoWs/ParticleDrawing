package work.nekow.particledrawing.core.client

import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Block
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.CAPACITY
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.DrawConsumer
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Frame
import work.nekow.particledrawing.core.client.ParticleInstanceDraws.Material

/** 统一缓冲保留 128 条的存储和裁剪单元。只有提交时才合并物理上连续的单元。 */
internal class UniformInstanceRuns(private val capacity: Capacity) : DrawConsumer {
    fun interface Capacity {
        fun forMaterial(material: Material): Int
    }

    private var output: DrawConsumer? = null
    private var material: Material? = null
    private var first: Block? = null
    private var frame: Frame? = null
    private var size = 0
    private var runLimit = CAPACITY

    inline fun collect(target: DrawConsumer, submit: (DrawConsumer) -> Unit) {
        output = target
        try {
            submit(this)
            flush()
        } finally {
            output = null
            material = null
            first = null
            frame = null
            size = 0
        }
    }

    override fun draw(material: Material, block: Block, frame: Frame, order: IntArray?, count: Int) {
        // order 在回调后即被复用。非连续的透明实例必须即时提交。
        if (order != null || block.pageSet == null) {
            flush()
            output!!.draw(material, block, frame, order, count)
            return
        }
        val start = first
        if (start != null && this.material === material && this.frame === frame &&
            start.pageSet === block.pageSet && size % CAPACITY == 0 &&
            start.pageIndex + size / CAPACITY == block.pageIndex
        ) {
            // 直到一批确实能合并第二页才选管线，长批次不必逐页重复查询。
            if (size == CAPACITY) runLimit = capacity.forMaterial(material)
            if (size + count <= runLimit) {
                size += count
                return
            }
        }
        flush()
        this.material = material
        this.frame = frame
        first = block
        size = count
    }

    private fun flush() {
        val block = first ?: return
        output!!.draw(material!!, block, frame!!, null, size)
        first = null
    }

    companion object {
        const val MAX_CAPACITY = 8192
        private const val BYTES = ParticleInstanceDraws.BLOCK_BYTES
        const val RECORD_BYTES = BYTES / CAPACITY

        /**
         * 静态种子总是从头连续提交，只有多于一小页的尾批需要补齐。
         * 动态页可能因裁剪从任意位置开始，最晚起点是倒数第二小页。
         */
        fun arenaBytes(bytes: Int, range: Int, seeds: Boolean): Long {
            if (range <= BYTES || bytes < 2 * BYTES) return bytes.toLong()
            val remainder = bytes % range
            val padding = when {
                !seeds -> range - 2 * BYTES
                remainder > BYTES -> range - remainder
                else -> 0
            }
            return bytes.toLong() + padding
        }

        /** 不跨越为对齐而插入的空隙。失败时逐档减半，原版着色器从始至终保持可用。 */
        fun select(blockLimit: Long, alignment: Int, accept: (Int) -> Boolean): Int {
            if (alignment <= 0 || BYTES % alignment != 0) return CAPACITY
            var capacity = MAX_CAPACITY
            while (capacity > CAPACITY) {
                if (capacity * RECORD_BYTES <= blockLimit && accept(capacity)) return capacity
                capacity /= 2
            }
            return CAPACITY
        }
    }
}
