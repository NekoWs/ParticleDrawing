package work.nekow.particledrawing.animation

import java.util.UUID

/** 每名接收者只重放自己收到过的变量，避免把定向覆盖发给同场的其他玩家。 */
internal class DeliveredVariables(private val names: Set<String>) {
    private val byPlayer = HashMap<UUID, PlaybackVariables>()

    fun update(player: UUID, name: String, value: String) {
        if (name in names) byPlayer.getOrPut(player) { PlaybackVariables(names) }.update(name, value)
    }

    fun replay(player: UUID, send: (String, String) -> Unit) {
        byPlayer[player]?.replay(send)
    }
}

/** 只重放播放器实际接受的覆盖值。无效的后续赋值不会撤销之前的有效值。 */
internal class PlaybackVariables(private val names: Set<String>? = null) {
    private val values = LinkedHashMap<String, String>()
    private var pendingNameChars = 0

    fun update(name: String, value: String) {
        if (names != null && name !in names) return
        val number = value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return
        // 等待文件期间还不知道变量表，限制未核对的名称总量。
        if (names == null && name !in values) {
            if (values.size >= 1024 || pendingNameChars + name.length > 32768) return
            pendingNameChars += name.length
        }
        values[name] = number.toString()
    }

    fun replay(accept: (String, String) -> Unit) {
        for ((name, value) in values) accept(name, value)
    }
}
