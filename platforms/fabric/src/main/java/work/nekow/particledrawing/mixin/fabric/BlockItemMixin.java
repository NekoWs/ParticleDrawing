package work.nekow.particledrawing.mixin.fabric;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import work.nekow.particledrawing.fabric.FabricRuntimeEvents;

@Mixin(BlockItem.class)
abstract class BlockItemMixin {
    @WrapMethod(method = "placeBlock")
    private boolean pd$placeBlock(BlockPlaceContext context, BlockState state, Operation<Boolean> original) {
        if (!(context.getLevel() instanceof ServerLevel level)) {
            return original.call(context, state);
        }
        var pos = context.getClickedPos();
        var previous = level.getBlockState(pos);
        var placed = original.call(context, state);
        if (placed) FabricRuntimeEvents.blockPlaced(level, pos, level.getBlockState(pos), previous);
        return placed;
    }
}
