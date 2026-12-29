package work.nekow.particledrawing.selftest

import com.mojang.brigadier.suggestion.Suggestions
import io.netty.buffer.Unpooled
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.network.FriendlyByteBuf

internal object SuggestionPacket {
    fun suggestions(packet: ClientboundCommandSuggestionsPacket): Suggestions = packet.suggestions

    fun roundTrip(server: MinecraftServer, packet: ClientboundCommandSuggestionsPacket): Suggestions {
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        try {
            packet.write(buffer)
            return ClientboundCommandSuggestionsPacket(buffer).suggestions
        } finally {
            buffer.release()
        }
    }
}
