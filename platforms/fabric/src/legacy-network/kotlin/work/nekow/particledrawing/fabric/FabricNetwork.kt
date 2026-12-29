package work.nekow.particledrawing.fabric

import net.fabricmc.fabric.api.client.networking.v1.ClientLoginNetworking
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents
import net.fabricmc.fabric.api.networking.v1.ServerLoginNetworking
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import work.nekow.particledrawing.ParticleDrawing
import work.nekow.particledrawing.core.network.AnimationSyncBeginPayload
import work.nekow.particledrawing.core.network.CustomPacketPayload
import work.nekow.particledrawing.core.network.FragmentedPayloads
import work.nekow.particledrawing.core.network.NetworkHandler
import work.nekow.particledrawing.core.network.PlayPayloads
import work.nekow.particledrawing.mixin.fabric.ServerConnectionAccessor
import work.nekow.particledrawing.platform.InstallationMode
import work.nekow.particledrawing.platform.minecraftId
import java.util.concurrent.CompletableFuture

internal object FabricNetwork {
    private val handshake = minecraftId(ParticleDrawing.MODID, "protocol_${NetworkHandler.PROTOCOL}")

    fun register() {
        ServerLoginConnectionEvents.QUERY_START.register { _, _, sender, _ ->
            sender.sendPacket(handshake, PacketByteBufs.empty())
        }
        ServerLoginNetworking.registerGlobalReceiver(handshake) { _, handler, understood, _, _, _ ->
            if (!understood) handler.disconnect(Component.literal(
                "ParticleDrawing requires a matching Fabric build (protocol ${NetworkHandler.PROTOCOL})."))
        }
        if (InstallationMode.isStandalone()) ServerPlayConnectionEvents.JOIN.register { handler, _, _ ->
            sendToPlayer(handler.player, AnimationSyncBeginPayload)
        }
        for (route in PlayPayloads.serverRoutes) {
            ServerPlayNetworking.registerGlobalReceiver(route.id) { server, player, listener, buffer, _ ->
                val connection = (listener as ServerConnectionAccessor).pdrawGetConnection()
                route.receive(route.read(buffer), PlayPayloads.Context(connection, player, server::execute) {
                    sendToPlayer(player, it)
                })
            }
        }
    }

    fun registerClient() {
        ClientLoginNetworking.registerGlobalReceiver(handshake) { _, _, _, _ ->
            CompletableFuture.completedFuture(PacketByteBufs.empty())
        }
        for (route in PlayPayloads.clientRoutes) {
            ClientPlayNetworking.registerGlobalReceiver(route.id) { client, listener, buffer, sender ->
                route.receive(route.read(buffer), PlayPayloads.Context(listener.connection, null, client::execute) {
                    FragmentedPayloads.send(it) { part -> sender.sendPacket(part.type().id(), encode(part, false)) }
                })
            }
        }
    }

    fun encode(payload: CustomPacketPayload, clientbound: Boolean) = PacketByteBufs.create().apply {
        try {
            PlayPayloads.route(payload.type().id(), clientbound).write(this, payload)
        } catch (failure: Throwable) {
            release()
            throw failure
        }
    }

    fun sendToPlayer(player: ServerPlayer, payload: CustomPacketPayload) {
        FragmentedPayloads.send(payload) { part ->
            ServerPlayNetworking.send(player, part.type().id(), encode(part, true))
        }
    }
}
