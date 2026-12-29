package com.darkgreen_world.linkart.utility;

import com.darkgreen_world.linkart.configuration.LinkartConfiguration;
import com.darkgreen_world.linkart.mixin.MinecartAccessor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.core.jmx.Server;
import org.jetbrains.annotations.Nullable;

public class CartUtils {

    public static void spawnChainParticles(AbstractMinecart entity) {
        Level level = entity.level();
        if (!level.isClientSide()) {
            ((ServerLevel) level).sendParticles(new ItemParticleOption(ParticleTypes.ITEM, entity.linkart$getLinkItem().getItem()), entity.getX(), entity.getY() + 0.3, entity.getZ(), 15, 0.2, 0.2, 0.2, 0.2);
        }
    }

    // Rail in the cart's block or the one below, as vanilla checks
    public static boolean isOnRails(AbstractMinecart entity) {
        Level level = entity.level();
        BlockPos pos = entity.blockPosition();
        return level.getBlockState(pos).getBlock() instanceof BaseRailBlock
                || level.getBlockState(pos.below()).getBlock() instanceof BaseRailBlock;
    }

    public static boolean approximatelyZero(double a) {
        return Math.abs(0 - a) < 0.00029146489604938;
    }

    public static void unlinkFromParent(AbstractMinecart entity) {
        if (entity == null) return;
        var following = entity.linkart$getFollowing();
        boolean hadJoint = entity.linkart$getFollowingJoint() != null;
        if (following == null && !hadJoint) return;

        if (following != null) {
            following.linkart$setFollower(null);
            following.linkart$setFollowerJoint(null);
        }
        entity.linkart$setFollowing(null);
        entity.linkart$setFollowingJoint(null);

        if (!entity.linkart$getLinkItem().isEmpty()) {
            entity.spawnAtLocation((ServerLevel) entity.level(), entity.linkart$getLinkItem());
        }

        entity.linkart$setLinkItem(ItemStack.EMPTY);
    }

    public static void linkTo(AbstractMinecart minecart, AbstractMinecart to, ItemStack linkingItem) {
        minecart.linkart$setFollowing(to);
        minecart.linkart$setFollowingJoint(null);
        to.linkart$setFollower(minecart);
        to.linkart$setFollowerJoint(null);

        if (!linkingItem.isEmpty()) {
            ItemStack linkStack = linkingItem.copy();
            linkStack.setCount(1);
            minecart.linkart$setLinkItem(linkStack);
        }

        CartUtils.spawnChainParticles(minecart);
    }

    // Vanilla speed limit in blocks per tick. Only valid for the front cart.
    public static double speedLimit(AbstractMinecart entity) {
        return ((MinecartAccessor) entity).linkart$getMaxSpeed((ServerLevel) entity.level());
    }

    public static boolean hasFreeEnd(AbstractMinecart entity) {
        return entity.linkart$getFollowing() == null || entity.linkart$getFollower() == null;
    }

    /** The carts of the train a cart belongs to, in the order of its chain. */
    public static List<AbstractMinecart> train(AbstractMinecart cart) {
        AbstractMinecart first = cart;
        for (int i = 0; i < MAX_CARTS && first.linkart$getFollowing() != null; i++) {
            first = first.linkart$getFollowing();
        }

        List<AbstractMinecart> carts = new ArrayList<>();
        for (AbstractMinecart next = first; next != null && carts.size() < MAX_CARTS; next = next.linkart$getFollower()) {
            carts.add(next);
        }

        return carts;
    }

    // Reverses the chain. The train itself is unaffected.
    public static void reverse(AbstractMinecart cart) {
        List<AbstractMinecart> carts = train(cart);
        List<ItemStack> linkItems = new ArrayList<>();
        List<PortalJoint> followingJoints = new ArrayList<>();
        for (AbstractMinecart member : carts) {
            linkItems.add(member.linkart$getLinkItem());
            followingJoints.add(member.linkart$getFollowingJoint());
        }

        for (int i = 0; i < carts.size(); i++) {
            AbstractMinecart member = carts.get(i);
            CartMotion motion = member.linkart$getMotion();
            Vec3 facing = motion.facing;
            boolean last = i + 1 == carts.size();

            member.linkart$setFollowing(last ? null : carts.get(i + 1));
            member.linkart$setFollower(i == 0 ? null : carts.get(i - 1));
            PortalJoint newFollowingJoint = last || followingJoints.get(i + 1) == null ? null : followingJoints.get(i + 1).reversed();
            PortalJoint newFollowerJoint = i == 0 || followingJoints.get(i) == null ? null : followingJoints.get(i).reversed();
            member.linkart$setFollowingJoint(newFollowingJoint);
            member.linkart$setFollowerJoint(newFollowerJoint);
            // The follower holds the link item
            member.linkart$setLinkItem(last ? ItemStack.EMPTY : linkItems.get(i + 1));
            // setFollowing clears the facing, so this goes after it
            motion.reverse(facing);
        }
    }

    private static final int MAX_CARTS = 1024;

    // better_minecart_with_furnace's acceleration limit, and where it takes the speed its engine gave, when it is there
    public static final boolean BETTER_MINECART_WITH_FURNACE = FabricLoader.getInstance().isModLoaded("better_minecart_with_furnace");
    public static final boolean FLASH_CARTS = FabricLoader.getInstance().isModLoaded("flash_carts");
    private static final @Nullable Field MOD_MAX_ACCELERATION;
    public static final @Nullable Method SET_ENGINE_VELOCITY;

    static {
        Field field = null;
        Method method = null;
        try {
            if (BETTER_MINECART_WITH_FURNACE) {
                field = Class.forName("com.darkgreen_world.betterminecartwithfurnace.ModConfig").getField("maxAcceleration");
                method = Class.forName("com.darkgreen_world.betterminecartwithfurnace.BetterMinecartWithFurnace$Engine")
                        .getMethod("betterMinecartWithFurnace$setEngineVelocity", Vec3.class);
            }
        } catch (ReflectiveOperationException ignored) {
        }
        MOD_MAX_ACCELERATION = field;
        SET_ENGINE_VELOCITY = method;
    }

    /**
     * Speed along a furnace minecart's push after a tick of it.
     *
     * @param along speed along the push, the rest of the physics done
     * @param before speed along the push at the start of the tick
     */
    public static double driven(double along, double before, double push, int carts, double water) {
        double limit = LinkartConfiguration.furnaceMaxAcceleration;
        try {
            if (MOD_MAX_ACCELERATION != null) limit = MOD_MAX_ACCELERATION.getDouble(null);
        } catch (IllegalAccessException ignored) {
        }

        limit *= water;
        double gain = water * push / (carts * 8);
        double speed = along + (limit > 0 ? Math.min(gain, Math.max(before - along, 0) + limit) : gain);
        return speed >= 0 && speed < 0.0101 ? 0.0101 : speed;
    }

    // Plans a train's tick: its speed , its direction, and who follows whom.
    public static void plan(AbstractMinecart cart) {
        if (cart.linkart$getMotion().plannedThisTick()) return;
        // A crash can break the train: plan again for what is left
        if (!plan(cart, true)) plan(cart, false);
    }

    private static boolean plan(AbstractMinecart cart, boolean mayBreak) {
        CartMotion motion = cart.linkart$getMotion();

        if (cart.linkart$getFollowing() == null && cart.linkart$getFollower() == null) {
            motion.clear();
            return true;
        }

        List<AbstractMinecart> carts = train(cart);

        if (carts.size() < 2 || !carts.contains(cart)) {
            motion.clear();
            return true;
        }

        // Flash Carts gives each cart its own physics and can change it later. A train runs on one kind, so it comes
        // apart where they differ, telling whoever is near enough to see it
        List<AbstractMinecart> uncoupled = new ArrayList<>();
        for (int i = 0; i + 1 < carts.size(); i++) {
            AbstractMinecart behind = carts.get(i + 1);
            if ((carts.get(i).getBehavior() instanceof NewMinecartBehavior) == (behind.getBehavior() instanceof NewMinecartBehavior)) continue;

            unlinkFromParent(behind);
            uncoupled.add(behind);
        }
        if (!uncoupled.isEmpty()) {
            for (ServerPlayer player : ((ServerLevel) cart.level()).players()) {
                if (uncoupled.stream().anyMatch(other -> other.level() == player.level() && player.distanceToSqr(other) < 16 * 16)) {
                    player.sendOverlayMessage(Component.translatable("linkart.message.physics_uncoupled").withStyle(ChatFormatting.YELLOW));
                }
            }
            return false;
        }

        double total = 0;
        int count = 0;
        double obstructed = Double.NaN;
        AbstractMinecart stopped = null;
        double impact = 0;
        double handDriven = 0;
        int hands = 0;
        double shoves = 0;
        double thrust = 0;
        double engines = 0;
        double kept = 0;
        boolean blockedForward = false;
        boolean blockedBackward = false;
        boolean straddlingPortal = false;

        for (AbstractMinecart member : carts) {
            if (member.linkart$getFollowingJoint() != null) straddlingPortal = true;
            CartMotion state = member.linkart$getMotion();
            // Speed limits as they are
            state.speedCap = 0;

            // Blocked: moved < 1/4 commanded (inactive rail halves it)
            if (!state.leading && !state.staying && Math.abs(state.commanded) > 0.05
                    && Math.abs(state.travelled) < 0.25 * Math.abs(state.commanded)) {
                if (state.commanded > 0) blockedForward = true;
                else blockedBackward = true;
            }

            Vec3 facing = state.facing != null ? state.facing : towardsFirst(member);

            if (facing != null) {
                double push = state.thrust.x * facing.x + state.thrust.z * facing.z;
                if (Math.signum(push) * state.trainSpeed < speedLimit(member)) {
                    thrust += push;
                    engines += Math.abs(push);
                    kept += Math.abs(push) * (member.isInWater() ? 0.1 : 1);
                }
            }

            if (state.mode == CartMotion.Mode.SLAVED) continue;

            Vec3 velocity = member.getDeltaMovement().add(state.pushed);
            double actual = facing == null ? 0 : velocity.x * facing.x + velocity.z * facing.z;
            // Old minecart physics keep up to 2 a tick of speed but move a ridden cart by three quarters of it, and no
            // more than the limit. They point the speed along an axis when the cart goes on to the next block, whichever
            // way the track runs
            if (!(member.getBehavior() instanceof NewMinecartBehavior)) {
                double moves = velocity.horizontalDistance() * (member.isVehicle() ? 0.75 : 1);
                actual = Math.copySign(Math.min(moves, speedLimit(member)), actual);
            }
            double shove = facing == null ? 0 : state.pushed.x * facing.x + state.pushed.z * facing.z;
            shoves += shove;

            if (state.mode == CartMotion.Mode.DRIVEN) {
                // What this cart's physics, and anything pushing it since, made of the speed it was given
                double estimate = state.trainSpeed + actual - state.commanded;
                // Falling short of a speed that included catching up is standing still at worst, not going backwards
                double way = Math.signum(state.trainSpeed);
                if (way != 0) estimate = way * Math.max(way * estimate, Math.min(way * actual, 0));
                total += estimate;

                if (state.leading && !state.staying && Math.abs(state.commanded) > 0.03 && actual / state.commanded < 0.75) {
                    // Without shoves, which are shared out below
                    obstructed = actual - shove;
                    stopped = member;
                    // Train speed can exceed the front cart's limit
                    impact = Math.min(Math.abs(state.commanded - actual), speedLimit(member));
                }

                // Vanilla lets a rider push by 0.001 a tick, below a speed of 0.1
                if (Math.abs(state.trainSpeed) < 0.1 && Math.abs(actual - state.commanded) > 0.001 / 2
                        && member.getFirstPassenger() instanceof Player) {
                    handDriven += estimate;
                    hands++;
                }
            } else {
                total += actual;
            }

            count++;
        }

        if (mayBreak && stopped != null && crash(stopped, impact)) return false;

        double speed;
        if (!Double.isNaN(obstructed)) {
            // The train goes no further than its front cart, give or take its share of the shoves
            speed = obstructed + shoves / count;
        } else if (hands > 0) {
            // A rider's push is too small to share out: follow the ridden cart
            speed = handDriven / hands;
        } else if (count > 0) {
            speed = total / count;
        } else {
            speed = carts.get(0).linkart$getMotion().trainSpeed;
        }

        double limit = LinkartConfiguration.trainMaxAcceleration;
        double most = limit > 0 ? (motion.mode != CartMotion.Mode.FREE ? motion.trainTravel : Math.abs(speed)) + limit : Double.NaN;

        // Furnace minecarts drive the train
        if (thrust != 0) {
            double way = Math.signum(thrust);
            speed = way * driven(way * speed, way * motion.trainSpeed, Math.abs(thrust), carts.size(), kept / engines);
        }
        if (Math.abs(speed) > most) speed = Math.copySign(most, speed);

        // A cart that can't get on holds up the whole train
        boolean held = speed > 0 && blockedForward || speed < 0 && blockedBackward;
        if (held) speed = 0;

        // Vanilla's standstill threshold
        if (!Double.isFinite(speed) || Math.abs(speed) < 1.0E-5) speed = 0;

        int direction = speed < 0 ? -1 : 1;

        for (int i = 0; i < carts.size(); i++) {
            int ahead = i - direction;
            int trailing = direction > 0 ? carts.size() - 1 - i : i;
            carts.get(i).linkart$getMotion().assign(ahead >= 0 && ahead < carts.size() ? carts.get(ahead) : null, direction, speed, trailing);
        }
        carts.get(direction > 0 ? 0 : carts.size() - 1).linkart$getMotion().left = most;

        if (straddlingPortal) {
            PortalUtils.keepStraddlingLoaded(carts, speed);
        }

        return true;
    }

    // Sheds carts from the back while breakLoadPerCart * carts * speed^2 exceeds 940 (20 carts at 48 by default).
    // Returns the first cart let go, or null if the train held.
    public static @Nullable AbstractMinecart strain(AbstractMinecart puller, AbstractMinecart pulled, double speed) {
        double load = LinkartConfiguration.breakLoadPerCart;
        if (load <= 0 || speed <= 0) return null;

        double perSecond = speed * 20;
        double longest = 940 / (load * perSecond * perSecond);
        // Includes the pulling cart
        int allowed = (int) Math.min(Math.max(longest - 1, 0), MAX_CARTS);

        CartMotion motion = pulled.linkart$getMotion();
        if (motion.trailing + 1 <= allowed) return null;

        AbstractMinecart last = puller;
        AbstractMinecart loose = pulled;

        for (int i = 0; i < allowed && loose != null; i++) {
            last = loose;
            loose = behind(loose, motion.direction);
        }

        if (loose == null) return null;

        if (loose.linkart$getFollowing() == last) {
            unlinkFromParent(loose);
        } else if (last.linkart$getFollowing() == loose) {
            unlinkFromParent(last);
        } else {
            return null;
        }

        return loose;
    }

    /** The next cart towards the back of a train going the given way along its chain. */
    public static @Nullable AbstractMinecart behind(AbstractMinecart cart, int direction) {
        return direction > 0 ? cart.linkart$getFollower() : cart.linkart$getFollowing();
    }

    // The front cart was stopped: carts its links can't hold break off and keep their speed.
    private static boolean crash(AbstractMinecart stopped, double impact) {
        int direction = stopped.linkart$getMotion().direction;
        AbstractMinecart pulled = behind(stopped, direction);
        if (pulled == null) return false;

        AbstractMinecart loose = strain(stopped, pulled, impact);
        if (loose == null) return false;

        for (int i = 0; loose != null && i < MAX_CARTS; i++) {
            CartMotion state = loose.linkart$getMotion();

            if (state.mode == CartMotion.Mode.DRIVEN && state.facing != null) {
                Vec3 velocity = loose.getDeltaMovement();
                double speed = state.trainSpeed + velocity.x * state.facing.x + velocity.z * state.facing.z - state.commanded;
                loose.setDeltaMovement(state.facing.x * speed, velocity.y, state.facing.z * speed);
            }

            state.mode = CartMotion.Mode.FREE;
            loose = behind(loose, direction);
        }

        return true;
    }

    /** Where the first cart of the chain lies, judging by the carts next to this one at the start of the tick. */
    public static @Nullable Vec3 towardsFirst(AbstractMinecart cart) {
        Vec3 position = startOf(cart);
        AbstractMinecart following = cart.linkart$getFollowing();
        Vec3 direction;

        if (following != null) {
            Vec3 followingPos = startOfInViewerDim(cart, following);
            if (followingPos == null) return null;
            direction = position.vectorTo(followingPos);
        } else {
            AbstractMinecart follower = cart.linkart$getFollower();
            if (follower == null) return null;
            Vec3 followerPos = startOfInViewerDim(cart, follower);
            if (followerPos == null) return null;
            direction = followerPos.vectorTo(position);
        }

        return horizontal(direction);
    }

    public static @Nullable Vec3 horizontal(Vec3 direction) {
        double length = direction.horizontalDistance();
        return length > 1.0E-4 ? new Vec3(direction.x / length, 0, direction.z / length) : null;
    }

    private static @Nullable Vec3 startOfInViewerDim(AbstractMinecart viewer, AbstractMinecart target) {
        Vec3 pos = startOf(target);
        if (viewer.level() == target.level()) return pos;
        PortalJoint joint = viewer.linkart$getJointWith(target);
        return joint != null ? joint.virtualPosition(viewer, target, pos) : null;
    }

    private static Vec3 startOf(AbstractMinecart cart) {
        CartMotion motion = cart.linkart$getMotion();
        return motion.tickedThisTick() ? motion.start : cart.position();
    }

    public record RailLink(Vec3 followerFacing, Vec3 followingFacing, int steps) {}

    public static @Nullable RailLink findRailLink(AbstractMinecart follower, AbstractMinecart following, int maxSteps) {
        if (follower.level() != following.level()) return null;
        Level level = follower.level();
        BlockPos start = railPos(follower);
        BlockPos target = railPos(following);
        if (start == null || target == null) return null;

        RailShape startShape = railShape(level, start);
        if (startShape == null) return null;

        if (start.equals(target)) {
            Vec3i[] exits = railExits(startShape);
            Vec3 tangent = horizontal(new Vec3(exits[1].getX() - exits[0].getX(), 0, exits[1].getZ() - exits[0].getZ()));
            if (tangent == null) return null;
            Vec3 delta = following.position().subtract(follower.position());
            Vec3 dir = delta.x * tangent.x + delta.z * tangent.z < 0 ? tangent.reverse() : tangent;
            return new RailLink(dir, dir, 0);
        }

        Vec3i[] startExits = railExits(startShape);
        RailLink first = traceRail(level, start, startExits[0], startExits[1], target, maxSteps);
        RailLink second = traceRail(level, start, startExits[1], startExits[0], target, maxSteps);
        if (first == null) return second;
        if (second == null) return first;
        if (first.steps != second.steps) return first.steps < second.steps ? first : second;
        Vec3 delta = following.position().subtract(follower.position());
        double d1 = delta.x * first.followerFacing.x + delta.z * first.followerFacing.z;
        double d2 = delta.x * second.followerFacing.x + delta.z * second.followerFacing.z;
        return d1 >= d2 ? first : second;
    }

    private static @Nullable RailLink traceRail(Level level, BlockPos start, Vec3i startOut, Vec3i startIn, BlockPos target, int maxSteps) {
        Vec3 followerFacing = horizontal(new Vec3(startOut.getX() - startIn.getX(), 0, startOut.getZ() - startIn.getZ()));
        if (followerFacing == null) return null;

        BlockPos cur = start;
        Vec3i out = startOut;
        for (int step = 1; step <= maxSteps; step++) {
            BlockPos next = stepRail(level, cur, out);
            if (next == null) return null;
            RailShape nextShape = railShape(level, next);
            if (nextShape == null) return null;

            int stepY = next.getY() - cur.getY();
            Vec3i[] exits = railExits(nextShape);
            Vec3i nextIn;
            Vec3i nextOut;
            if (connectsBack(exits[0], out, stepY)) {
                nextIn = exits[0];
                nextOut = exits[1];
            } else if (connectsBack(exits[1], out, stepY)) {
                nextIn = exits[1];
                nextOut = exits[0];
            } else {
                return null;
            }

            if (next.equals(target)) {
                Vec3 followingFacing = horizontal(new Vec3(nextOut.getX() - nextIn.getX(), 0, nextOut.getZ() - nextIn.getZ()));
                return followingFacing == null ? null : new RailLink(followerFacing, followingFacing, step);
            }

            cur = next;
            out = nextOut;
        }
        return null;
    }

    private static @Nullable BlockPos stepRail(Level level, BlockPos pos, Vec3i exit) {
        if (exit.getY() > 0) {
            BlockPos up = pos.offset(exit.getX(), 1, exit.getZ());
            return BaseRailBlock.isRail(level.getBlockState(up)) ? up : null;
        }
        BlockPos flat = pos.offset(exit.getX(), 0, exit.getZ());
        if (BaseRailBlock.isRail(level.getBlockState(flat))) return flat;
        BlockPos down = pos.offset(exit.getX(), -1, exit.getZ());
        return BaseRailBlock.isRail(level.getBlockState(down)) ? down : null;
    }

    private static boolean connectsBack(Vec3i nextExit, Vec3i prevOut, int stepY) {
        return nextExit.getX() == -prevOut.getX()
                && nextExit.getZ() == -prevOut.getZ()
                && nextExit.getY() == (stepY < 0 ? 1 : 0);
    }

    private static @Nullable BlockPos railPos(AbstractMinecart cart) {
        Level level = cart.level();
        BlockPos pos = cart.blockPosition();
        if (BaseRailBlock.isRail(level.getBlockState(pos))) return pos;
        BlockPos below = pos.below();
        return BaseRailBlock.isRail(level.getBlockState(below)) ? below : null;
    }

    private static @Nullable RailShape railShape(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof BaseRailBlock rail)) return null;
        return state.getValue(rail.getShapeProperty());
    }

    private static Vec3i[] railExits(RailShape shape) {
        return switch (shape) {
            case NORTH_SOUTH -> new Vec3i[]{new Vec3i(0, 0, -1), new Vec3i(0, 0, 1)};
            case EAST_WEST -> new Vec3i[]{new Vec3i(-1, 0, 0), new Vec3i(1, 0, 0)};
            case ASCENDING_EAST -> new Vec3i[]{new Vec3i(-1, 0, 0), new Vec3i(1, 1, 0)};
            case ASCENDING_WEST -> new Vec3i[]{new Vec3i(-1, 1, 0), new Vec3i(1, 0, 0)};
            case ASCENDING_NORTH -> new Vec3i[]{new Vec3i(0, 1, -1), new Vec3i(0, 0, 1)};
            case ASCENDING_SOUTH -> new Vec3i[]{new Vec3i(0, 0, -1), new Vec3i(0, 1, 1)};
            case SOUTH_EAST -> new Vec3i[]{new Vec3i(0, 0, 1), new Vec3i(1, 0, 0)};
            case SOUTH_WEST -> new Vec3i[]{new Vec3i(0, 0, 1), new Vec3i(-1, 0, 0)};
            case NORTH_WEST -> new Vec3i[]{new Vec3i(0, 0, -1), new Vec3i(-1, 0, 0)};
            case NORTH_EAST -> new Vec3i[]{new Vec3i(0, 0, -1), new Vec3i(1, 0, 0)};
        };
    }
}
