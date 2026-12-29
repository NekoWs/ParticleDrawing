package work.nekow.particledrawing.selftest

import com.mojang.brigadier.suggestion.Suggestions
import io.netty.buffer.Unpooled
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.server.MinecraftServer
import net.minecraft.network.RegistryFriendlyByteBuf

internal object SuggestionPacket {
    fun suggestions(packet: ClientboundCommandSuggestionsPacket): Suggestions = packet.toSuggestions()

    fun roundTrip(server: MinecraftServer, packet: ClientboundCommandSuggestionsPacket): Suggestions {
        val buffer = RegistryFriendlyByteBuf(Unpooled.buffer(), server.registryAccess())
        try {
            ClientboundCommandSuggestionsPacket.STREAM_CODEC.encode(buffer, packet)
            return ClientboundCommandSuggestionsPacket.STREAM_CODEC.decode(buffer).toSuggestions()
        } finally {
            buffer.release()
        }
    }
}
