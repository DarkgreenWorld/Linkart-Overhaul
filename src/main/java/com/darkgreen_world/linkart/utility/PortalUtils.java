package com.darkgreen_world.linkart.utility;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

public final class PortalUtils {

    private PortalUtils() {}

    public static boolean isNetherPortal(Entity entity, Level level) {
        if (entity.portalProcess == null) return false;
        if (entity.portalProcess.isSamePortal((Portal) Blocks.NETHER_PORTAL)) return true;
        return level.getBlockState(entity.portalProcess.getEntryPosition()).getBlock() instanceof NetherPortalBlock;
    }

    private static final int PORTAL_TICKET_RADIUS = 2;
    private static final int PORTAL_TICKET_REFRESH_INTERVAL = 40;

    private record TicketKey(ResourceKey<Level> dim, ChunkPos pos) {}

    public static void keepStraddlingLoaded(List<AbstractMinecart> carts, double speed) {
        if (Math.abs(speed) <= 1.0E-4 || carts.isEmpty()) return;
        if (!(carts.get(0).level() instanceof ServerLevel firstLevel)) return;
        if (firstLevel.getServer().getTickCount() % PORTAL_TICKET_REFRESH_INTERVAL != 0) return;

        Set<TicketKey> ticketed = new HashSet<>();

        for (AbstractMinecart cart : carts) {
            if (cart.isRemoved() || !(cart.level() instanceof ServerLevel level)) continue;
            addTicketOnce(level, cart.chunkPosition(), PORTAL_TICKET_RADIUS, ticketed);

            PortalJoint joint = cart.linkart$getFollowingJoint();
            if (joint != null) {
                MinecraftServer server = level.getServer();
                addJointTickets(server, joint, PORTAL_TICKET_RADIUS, ticketed);
            }
        }
    }

    private static void addJointTickets(MinecraftServer server, PortalJoint joint, int radius, Set<TicketKey> ticketed) {
        ServerLevel followingLevel = server.getLevel(joint.followingDim());
        if (followingLevel != null) {
            addTicketOnce(followingLevel, ChunkPos.containing(BlockPos.containing(joint.followingPortal())), radius, ticketed);
        }
        ServerLevel followerLevel = server.getLevel(joint.followerDim());
        if (followerLevel != null) {
            addTicketOnce(followerLevel, ChunkPos.containing(BlockPos.containing(joint.followerPortal())), radius, ticketed);
        }
    }

    private static void addTicketOnce(ServerLevel level, ChunkPos pos, int radius, Set<TicketKey> ticketed) {
        if (ticketed.add(new TicketKey(level.dimension(), pos))) {
            level.getChunkSource().addTicketWithRadius(TicketType.PORTAL, pos, radius);
        }
    }

    public static @Nullable Entity handleCrossDimensionTeleport(
            AbstractMinecart oldCart,
            ServerLevel oldLevel,
            ServerLevel newLevel,
            TeleportTransition transition,
            Supplier<@Nullable Entity> original
    ) {
        boolean hasLinks = oldCart.linkart$hasAnyLink();
        if (!hasLinks) {
            return original.get();
        }

        if (!isNetherPortal(oldCart, oldLevel)) {
            CartUtils.unlinkFromParent(oldCart);
            AbstractMinecart follower = oldCart.linkart$getFollower();
            if (follower != null) {
                CartUtils.unlinkFromParent(follower);
            } else if (oldCart.linkart$getFollowerJoint() != null) {
                oldCart.linkart$setFollower(null);
                oldCart.linkart$setFollowerJoint(null);
            }
            return original.get();
        }

        AbstractMinecart parent = oldCart.linkart$getFollowing();
        AbstractMinecart child = oldCart.linkart$getFollower();
        Vec3 entryPos = oldCart.position();
        float oldYRot = oldCart.getYRot();
        List<AbstractMinecart> trainBefore = CartUtils.train(oldCart);

        Set<TicketKey> ticketed = new HashSet<>();
        addTicketOnce(oldLevel, oldCart.chunkPosition(), PORTAL_TICKET_RADIUS, ticketed);
        for (AbstractMinecart member : trainBefore) {
            if (member.level() == oldLevel && !member.isRemoved()) {
                addTicketOnce(oldLevel, member.chunkPosition(), PORTAL_TICKET_RADIUS, ticketed);
            }
        }

        Entity result = original.get();
        if (!(result instanceof AbstractMinecart newCart)) {
            return result;
        }

        ResourceKey<Level> oldDim = oldLevel.dimension();
        ResourceKey<Level> newDim = newLevel.dimension();
        Vec3 exitPos = newCart.position();
        float yRotDelta = transition.relatives().contains(Relative.Y_ROT)
                ? transition.yRot()
                : (newCart.getYRot() - oldYRot);

        newCart.linkart$getMotion().copyPlanFrom(oldCart.linkart$getMotion(), yRotDelta);
        newCart.linkart$startPortalExitGrace(exitPos);

        if (parent != null && !parent.isRemoved()) {
            newCart.linkart$setFollowingRaw(parent);
            parent.linkart$setFollower(newCart);
            if (parent.linkart$getMotion().ahead == oldCart) {
                parent.linkart$getMotion().ahead = newCart;
            }

            ResourceKey<Level> parentDim = parent.level().dimension();
            if (parentDim.equals(newDim)) {
                newCart.linkart$setFollowingJoint(null);
                parent.linkart$setFollowerJoint(null);
            } else if (parentDim.equals(oldDim)) {
                PortalJoint joint = new PortalJoint(oldDim, entryPos, newDim, exitPos, -yRotDelta);
                newCart.linkart$setFollowingJoint(joint);
                parent.linkart$setFollowerJoint(joint);
            } else {
                CartUtils.unlinkFromParent(newCart);
            }
        } else {
            PortalJoint existing = newCart.linkart$getFollowingJoint();
            if (existing != null && existing.followingDim().equals(newDim)) {
                newCart.linkart$setFollowingJoint(null);
                AbstractMinecart resolved = newCart.linkart$getFollowing();
                if (resolved != null) {
                    resolved.linkart$setFollower(newCart);
                    resolved.linkart$setFollowerJoint(null);
                }
            }
        }

        if (child != null && !child.isRemoved()) {
            newCart.linkart$setFollower(child);
            child.linkart$setFollowingRaw(newCart);
            if (child.linkart$getMotion().ahead == oldCart) {
                child.linkart$getMotion().ahead = newCart;
            }

            ResourceKey<Level> childDim = child.level().dimension();
            if (childDim.equals(newDim)) {
                newCart.linkart$setFollowerJoint(null);
                child.linkart$setFollowingJoint(null);
            } else if (childDim.equals(oldDim)) {
                PortalJoint joint = new PortalJoint(newDim, exitPos, oldDim, entryPos, yRotDelta);
                newCart.linkart$setFollowerJoint(joint);
                child.linkart$setFollowingJoint(joint);
            } else {
                CartUtils.unlinkFromParent(child);
            }
        } else {
            PortalJoint existing = newCart.linkart$getFollowerJoint();
            if (existing != null && existing.followerDim().equals(newDim)) {
                newCart.linkart$setFollowerJoint(null);
                AbstractMinecart resolved = newCart.linkart$getFollower();
                if (resolved != null) {
                    resolved.linkart$setFollowingRaw(newCart);
                    resolved.linkart$setFollowingJoint(null);
                }
            }
        }

        return newCart;
    }
}
