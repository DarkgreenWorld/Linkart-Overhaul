package com.darkgreen_world.linkart.utility;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public record PortalJoint(
        ResourceKey<Level> followingDim,
        Vec3 followingPortal,
        ResourceKey<Level> followerDim,
        Vec3 followerPortal,
        float yRotToFollowing
) {

    public static final Codec<PortalJoint> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            ResourceKey.codec(Registries.DIMENSION).fieldOf("followingDim").forGetter(PortalJoint::followingDim),
            Vec3.CODEC.fieldOf("followingPortal").forGetter(PortalJoint::followingPortal),
            ResourceKey.codec(Registries.DIMENSION).fieldOf("followerDim").forGetter(PortalJoint::followerDim),
            Vec3.CODEC.fieldOf("followerPortal").forGetter(PortalJoint::followerPortal),
            Codec.FLOAT.fieldOf("yRotToFollowing").forGetter(PortalJoint::yRotToFollowing)
    ).apply(instance, PortalJoint::new));

    // Matches PositionMoveRotation's sign convention
    public static Vec3 rotateY(Vec3 vec, float yRotDeltaDeg) {
        if (Math.abs(yRotDeltaDeg) < 1.0E-4f) return vec;
        return vec.yRot((float) Math.toRadians(-yRotDeltaDeg));
    }

    public @Nullable ResourceKey<Level> otherDimension(ResourceKey<Level> myDim) {
        if (myDim.equals(followingDim)) return followerDim;
        if (myDim.equals(followerDim)) return followingDim;
        return null;
    }

    public @Nullable Vec3 localPortal(ResourceKey<Level> dim) {
        if (dim.equals(followingDim)) return followingPortal;
        if (dim.equals(followerDim)) return followerPortal;
        return null;
    }

    public @Nullable Vec3 virtualPosition(AbstractMinecart viewer, AbstractMinecart target, Vec3 targetPos) {
        ResourceKey<Level> viewerDim = viewer.level().dimension();
        ResourceKey<Level> targetDim = target.level().dimension();
        if (viewerDim.equals(targetDim)) return targetPos;

        if (viewerDim.equals(followerDim) && targetDim.equals(followingDim)) {
            Vec3 offset = targetPos.subtract(followingPortal);
            return followerPortal.add(rotateY(offset, -yRotToFollowing));
        }
        if (viewerDim.equals(followingDim) && targetDim.equals(followerDim)) {
            Vec3 offset = targetPos.subtract(followerPortal);
            return followingPortal.add(rotateY(offset, yRotToFollowing));
        }
        return null;
    }

    public @Nullable Vec3 virtualDirection(AbstractMinecart viewer, AbstractMinecart target, @Nullable Vec3 targetDir) {
        if (targetDir == null) return null;
        ResourceKey<Level> viewerDim = viewer.level().dimension();
        ResourceKey<Level> targetDim = target.level().dimension();
        if (viewerDim.equals(targetDim)) return targetDir;

        if (viewerDim.equals(followerDim) && targetDim.equals(followingDim)) {
            return rotateY(targetDir, -yRotToFollowing);
        }
        if (viewerDim.equals(followingDim) && targetDim.equals(followerDim)) {
            return rotateY(targetDir, yRotToFollowing);
        }
        return null;
    }

    public PortalJoint reversed() {
        return new PortalJoint(followerDim, followerPortal, followingDim, followingPortal, -yRotToFollowing);
    }
}
