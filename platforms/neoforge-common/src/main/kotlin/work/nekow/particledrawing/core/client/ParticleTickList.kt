package work.nekow.particledrawing.core.client

/**
 * 客户端主线程的寿命和缓动轮转表。出生追加，移除只清空本槽；空槽超过 1/8 才保序压缩。
 * 每刻先走一批缓动，再推进全体寿命，两个遍历期间均不增删粒子。
 */
internal class ParticleTickList {
    private var slots = arrayOfNulls<RenderParticle>(0)
    private var end = 0
    private var cursor = 0
    private var roundEnd = 0
    var size = 0
        private set

    fun add(particle: RenderParticle) {
        if (end == slots.size) {
            compactIfSparse()
            if (end == slots.size) slots = slots.copyOf(maxOf(64, end * 2))
        }
        particle.tickSlot = end
        slots[end++] = particle
        size++
    }

    fun remove(particle: RenderParticle) {
        val index = particle.tickSlot
        if (index < 0) return
        slots[index] = null
        particle.tickSlot = -1
        if (--size == 0) {
            cursor = 0
            roundEnd = 0
            end = 0
        }
    }

    private fun compactIfSparse() {
        if (end - size <= end / 8) return
        var write = 0
        var nextCursor = 0
        var nextRoundEnd = 0
        for (i in 0 until end) {
            val particle = slots[i] ?: continue
            if (i < cursor) nextCursor++
            if (i < roundEnd) nextRoundEnd++
            particle.tickSlot = write
            slots[write++] = particle
        }
        slots.fill(null, write, end)
        end = write
        cursor = nextCursor
        roundEnd = nextRoundEnd
    }

    inline fun forEach(action: (RenderParticle) -> Unit) {
        for (i in 0 until end) action(slots[i] ?: continue)
    }

    inline fun batch(limit: Int, action: (RenderParticle) -> Unit) {
        if (limit <= 0) return
        compactIfSparse()
        if (limit >= size) {
            cursor = 0
            roundEnd = 0
            forEach(action)
            return
        }
        // 固定本轮尾部，持续追加也能轮回开头。跨轮时本批已访问的区间不能再走一遍。
        if (cursor == roundEnd) {
            cursor = 0
            roundEnd = end
        }
        val start = cursor
        val stop = roundEnd
        var remaining = limit
        while (cursor < stop) {
            action(slots[cursor++] ?: continue)
            if (--remaining == 0) return
        }
        cursor = 0
        roundEnd = end
        while (cursor < start) {
            action(slots[cursor++] ?: continue)
            if (--remaining == 0) return
        }
        cursor = stop
        while (cursor < end) {
            action(slots[cursor++] ?: continue)
            if (--remaining == 0) return
        }
    }

    fun clear() {
        forEach { it.tickSlot = -1 }
        slots = arrayOfNulls(0)
        end = 0
        cursor = 0
        roundEnd = 0
        size = 0
    }
}
