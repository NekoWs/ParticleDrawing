package work.nekow.particledrawing.mixin;

import net.minecraft.network.protocol.game.ServerboundClientInformationPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.platform.PlayerViewDistance;

@Mixin(ServerGamePacketListenerImpl.class)
abstract class PlayerViewDistanceMixin implements PlayerViewDistance {
    @Unique private int particleDrawing$distance;

    @Inject(method = "handleClientInformation", at = @At("RETURN"))
    private void particleDrawing$rememberDistance(ServerboundClientInformationPacket packet, CallbackInfo ci) {
        particleDrawing$distance = packet.viewDistance();
    }

    @Override
    public int particleDrawingViewDistance() {
        return particleDrawing$distance;
    }
}
