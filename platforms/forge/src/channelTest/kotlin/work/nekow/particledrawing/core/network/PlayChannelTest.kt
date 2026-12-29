package work.nekow.particledrawing.core.network

import net.minecraftforge.network.NetworkRegistry
import work.nekow.particledrawing.platform.minecraftId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PlayChannelTest {
    @Test
    fun onlyTheRemoteServerMayOmitTheChannel() {
        // SimpleChannel 的事件监听器依赖游戏启动时的字节码转换。两个通道共享相同的注册和校验路径。
        playChannelBuilder().eventNetworkChannel()
        // 由 Forge 实际选择版本校验器，避免仅按 ChannelBuilder 的方法名推断方向。
        val channels = NetworkRegistry.buildChannelVersions().toMutableMap()
        val id = minecraftId("particledrawing", "play")
        val protocol = NetworkHandler.PROTOCOL.toInt()
        assertEquals(protocol, channels[id])
        for (fromClient in listOf(true, false)) {
            assertNull(NetworkRegistry.validateChannels(channels, fromClient))
            assertNotNull(NetworkRegistry.validateChannels(channels + (id to (protocol + 1)), fromClient))
        }
        channels.remove(id)
        assertNotNull(NetworkRegistry.validateChannels(channels, true))
        assertNull(NetworkRegistry.validateChannels(channels, false))
    }
}
