package com.darkgreen_world.linkart.api;

import com.darkgreen_world.linkart.utility.CartMotion;
import com.darkgreen_world.linkart.utility.PortalJoint;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public interface LinkableMinecart {

    default @Nullable AbstractMinecart linkart$getFollowing() {
        throw new IllegalStateException("Implemented via mixin");
    }

    default void linkart$setFollowing(AbstractMinecart following) {
        throw new IllegalStateException("Implemented via mixin");
    }

    // Does not clear facing
    default void linkart$setFollowingRaw(@Nullable AbstractMinecart following) {
        throw new IllegalStateException("Implemented via mixin");
    }

    default @Nullable AbstractMinecart linkart$getFollower() {
        throw new IllegalStateException("Implemented via mixin");
    }

    default void linkart$setFollower(AbstractMinecart follower) {
        throw new IllegalStateException("Implemented via mixin");
    }

    default @Nullable PortalJoint linkart$getFollowingJoint() {
        throw new IllegalStateException("Implemented via mixin");
    }

    default void linkart$setFollowingJoint(@Nullable PortalJoint joint) {
        throw new IllegalStateException("Implemented via mixin");
    }

    default @Nullable PortalJoint linkart$getFollowerJoint() {
        throw new IllegalStateException("Implemented via mixin");
    }

    default void linkart$setFollowerJoint(@Nullable PortalJoint joint) {
        throw new IllegalStateException("Implemented via mixin");
    }

    default @Nullable PortalJoint linkart$getJointWith(AbstractMinecart other) {
        throw new IllegalStateException("Implemented via mixin");
    }

    default boolean linkart$hasAnyLink() {
        throw new IllegalStateException("Implemented via mixin");
    }

    default void linkart$startPortalExitGrace(Vec3 exitOrigin) {
        throw new IllegalStateException("Implemented via mixin");
    }

    default boolean linkart$isInPortalTransition() {
        throw new IllegalStateException("Implemented via mixin");
    }

    default ItemStack linkart$getLinkItem() {
        throw new IllegalStateException("Implemented via mixin");
    }

    default void linkart$setLinkItem(ItemStack linkItem) {
        throw new IllegalStateException("Implemented via mixin");
    }

    default CartMotion linkart$getMotion() {
        throw new IllegalStateException("Implemented via mixin");
    }
}
