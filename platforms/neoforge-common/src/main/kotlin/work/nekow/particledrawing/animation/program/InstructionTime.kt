package work.nekow.particledrawing.animation.program

import net.minecraft.world.phys.Vec3

/**
 * 一个程序的有序指令流共用一个毫秒高位，从首次全量延续到各个追加包。
 * startMs 仍写原来的低 32 位。只有高位变化时才插入一条零速自转，旧端可直接解码，
 * 它不改变角度，也不计入完成时刻。高位可以减小，例如先预约远期动作，再追加近期动作。
 * 标记跟随指令一起保存和分包，迟到重放不依赖接收时刻猜测回绕次数。
 */
internal class InstructionTime {
    private var high = 0

    fun reset() { high = 0 }

    fun appendTo(out: MutableList<AnimInstruction>, ins: AnimInstruction, startMs: Long) {
        setHigh(out, (startMs ushr 32).toInt())
        out.add(ins.shiftStartMs(startMs.toInt() - ins.startMs))
    }

    /** 压缩后的全量快照必须与下一条实时追加使用相同的高位。 */
    fun alignTo(out: MutableList<AnimInstruction>, source: InstructionTime) = setHigh(out, source.high)

    private fun setHigh(out: MutableList<AnimInstruction>, next: Int) {
        if (next != high) {
            high = next
            out.add(AnimInstruction.Spin(TAG, Vec3(SIGNATURE, high.toDouble(), VERSION), 0.0))
        }
    }

    /** 返回 null 表示已消费时间标记。普通指令在接收时立即固定完整起点。 */
    fun readStartMs(ins: AnimInstruction): Long? {
        if (ins is AnimInstruction.Spin && ins.startMs == TAG && ins.radiansPerMs == 0.0 &&
            ins.axis.x == SIGNATURE && ins.axis.z == VERSION
        ) {
            val next = ins.axis.y.toInt()
            if (next >= 0 && next.toDouble() == ins.axis.y) {
                high = next
                return null
            }
        }
        return (high.toLong() shl 32) or Integer.toUnsignedLong(ins.startMs)
    }

    private companion object {
        // 组 API 的整刻起点低位恒为偶数，奇数 TAG 不会与实际自转相撞。
        const val TAG = 0x50444D53 // PDMS
        const val SIGNATURE = 0x54494D45.toDouble() // TIME
        const val VERSION = 1.0
    }
}
