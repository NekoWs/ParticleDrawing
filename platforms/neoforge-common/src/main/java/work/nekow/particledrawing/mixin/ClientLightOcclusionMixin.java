package work.nekow.particledrawing.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import work.nekow.particledrawing.lighting.ClientLightOccluders;

@Mixin(ClientLevel.class)
public abstract class ClientLightOcclusionMixin {
    // Server confirmations call Level.setBlock directly, bypassing ClientLevel.setBlock.
    @Inject(method = "setBlocksDirty", at = @At("RETURN"))
    private void pd$invalidateBlockShadow(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo result) {
        ClientLightOccluders.blockChanged((ClientLevel) (Object) this, pos);
    }

    @Inject(method = "onChunkLoaded", at = @At("RETURN"))
    private void pd$invalidateLoadedChunkShadows(ChunkPos pos, CallbackInfo result) {
        ClientLightOccluders.chunkChanged((ClientLevel) (Object) this, pos);
    }

    @Inject(method = "unload", at = @At("RETURN"))
    private void pd$invalidateUnloadedChunkShadows(LevelChunk chunk, CallbackInfo result) {
        ClientLightOccluders.chunkChanged((ClientLevel) (Object) this, chunk.getPos());
    }
}
