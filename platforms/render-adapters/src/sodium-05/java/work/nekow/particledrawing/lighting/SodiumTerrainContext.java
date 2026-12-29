package work.nekow.particledrawing.lighting;

import net.minecraft.core.BlockPos;
import org.joml.Vector3fc;

/** Sodium 0.4/0.5, Rubidium and Embeddium pass chunk-local offsets via BlockRenderContext. */
public interface SodiumTerrainContext {
    BlockPos particleDrawing$pos();
    Vector3fc particleDrawing$origin();
}
