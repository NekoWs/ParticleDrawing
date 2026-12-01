package work.nekow.particledrawing.mixin.fabric;

import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import work.nekow.particledrawing.core.server.ServerEntityParticleEffects;

@Mixin(Projectile.class)
abstract class ProjectileMixin {
    @Inject(method = "hitTargetOrDeflectSelf", at = @At("HEAD"))
    private void pd$onImpact(HitResult hit, CallbackInfoReturnable<?> ci) {
        ServerEntityParticleEffects.onImpact((Projectile) (Object) this, hit, false);
    }
}
