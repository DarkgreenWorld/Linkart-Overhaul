package com.darkgreen_world.linkart.mixin;

import com.darkgreen_world.linkart.utility.CartMotion;
import com.darkgreen_world.linkart.utility.CollisionUtils;
import com.darkgreen_world.linkart.utility.PortalUtils;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;

@Mixin(Entity.class)
public abstract class EntityMixin {

    @WrapMethod(method = "teleportCrossDimension")
    private Entity linkart$onTeleportCrossDimension(ServerLevel oldLevel, ServerLevel newLevel, TeleportTransition transition, Operation<Entity> original) {
        if (!((Object) this instanceof AbstractMinecart minecart)) {
            return original.call(oldLevel, newLevel, transition);
        }
        return PortalUtils.handleCrossDimensionTeleport(minecart, oldLevel, newLevel, transition, () -> original.call(oldLevel, newLevel, transition));
    }

    /*
    A linked cart's velocity is set anew every tick, so a shove only counts towards its train's speed. Left in the
    velocity it would reach the client, which plays the rolling sound for a cart that isn't moving.
    */
    @Inject(at = @At("HEAD"), method = "push(DDD)V", cancellable = true)
    void linkart$keepPush(double x, double y, double z, CallbackInfo ci) {
        if ((Object) this instanceof AbstractMinecart minecart && !minecart.level().isClientSide()
                && minecart.linkart$getMotion().mode != CartMotion.Mode.FREE) {
            minecart.linkart$getMotion().pushed = minecart.linkart$getMotion().pushed.add(x, y, z);
            ci.cancel();
        }
    }

    @Inject(at = @At("HEAD"), method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;", cancellable = true)
    void linkart$onRecalculateVelocity(Vec3 movement, CallbackInfoReturnable<Vec3> cir) {
        if ((Object) this instanceof AbstractMinecart minecart) {
            List<Entity> collisions = minecart.level().getEntities((Entity) (Object) this, minecart.getBoundingBox().expandTowards(movement));

            for (Entity entity : collisions) {
                if (!CollisionUtils.shouldCollide(minecart, entity) && minecart.level().getBlockState(minecart.blockPosition()).getBlock() instanceof BaseRailBlock) {
                    if (!minecart.level().isClientSide()) minecart.linkart$getMotion().mark(movement);
                    cir.setReturnValue(movement);
                    return;
                }
            }
        }
    }

    // A cart's path, one move at a time
    @Inject(at = @At("RETURN"), method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;")
    void linkart$markMove(Vec3 movement, CallbackInfoReturnable<Vec3> cir) {
        if ((Object) this instanceof AbstractMinecart minecart && !minecart.level().isClientSide()) {
            minecart.linkart$getMotion().mark(cir.getReturnValue());
        }
    }
}
