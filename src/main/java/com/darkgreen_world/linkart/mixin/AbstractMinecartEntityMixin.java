package com.darkgreen_world.linkart.mixin;

import com.darkgreen_world.linkart.api.LinkableMinecart;
import com.darkgreen_world.linkart.configuration.LinkartConfiguration;
import com.darkgreen_world.linkart.utility.CartMotion;
import com.darkgreen_world.linkart.utility.CartUtils;
import com.darkgreen_world.linkart.utility.CollisionUtils;
import com.darkgreen_world.linkart.utility.LoadingCarts;
import com.darkgreen_world.linkart.utility.PortalJoint;
import com.darkgreen_world.linkart.utility.PortalUtils;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.vehicle.DismountHelper;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartFurnace;
import net.minecraft.world.entity.vehicle.minecart.NewMinecartBehavior;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

@Mixin({AbstractMinecart.class})
public abstract class AbstractMinecartEntityMixin extends Entity implements LinkableMinecart {

    @Shadow @Final private static ImmutableMap<Pose, ImmutableList<Integer>> POSE_DISMOUNT_HEIGHTS;

    @Unique private AbstractMinecart linkart$following;
    @Unique private AbstractMinecart linkart$follower;
    @Unique private UUID linkart$followingUUID;
    @Unique private UUID linkart$followerUUID;
    @Unique private @Nullable PortalJoint linkart$followingJoint;
    @Unique private @Nullable PortalJoint linkart$followerJoint;
    @Unique private int linkart$portalExitGrace;
    @Unique private @Nullable Vec3 linkart$portalExitOrigin;
    @Unique private ItemStack linkart$itemStack = ItemStack.EMPTY;
    @Unique private final CartMotion linkart$motion = new CartMotion();
    @Unique private boolean linkart$wasMoving;
    @Unique private double linkart$speedAlone = Double.NaN;

    public AbstractMinecartEntityMixin(EntityType<?> type, Level level) {
        super(type, level);
    }

    @Inject(at = @At("HEAD"), method = "tick")
    private void linkart$tick(CallbackInfo ci) {
        if (level().isClientSide()) return;
        AbstractMinecart cast = (AbstractMinecart) (Object) this;
        CartMotion motion = this.linkart$motion;

        if (linkart$portalExitGrace > 0) {
            if (CartUtils.isOnRails(cast)
                    || linkart$portalExitOrigin == null
                    || position().distanceToSqr(linkart$portalExitOrigin) > 2.25) {
                linkart$portalExitGrace = 0;
                linkart$portalExitOrigin = null;
            } else {
                linkart$portalExitGrace--;
            }
        }

        CartUtils.plan(cast);
        // Not part of a train
        if (!motion.plannedThisTick()) {
            double limit = LinkartConfiguration.trainMaxAcceleration;
            if (limit <= 0 || Double.isNaN(linkart$speedAlone)) linkart$speedAlone = limit > 0 ? getDeltaMovement().horizontalDistance() : Double.NaN;
            motion.left = linkart$speedAlone + limit;
            return;
        }
        linkart$speedAlone = Double.NaN;

        linkart$wasMoving = getDeltaMovement().horizontalDistanceSqr() > 0;
        boolean onRails = CartUtils.isOnRails(cast) || linkart$isInPortalTransition();
        motion.begin(position(), onRails, !onRails && !onGround());

        if (motion.ahead == null) {
            linkart$lead(cast);
        } else {
            CartMotion other = motion.ahead.linkart$getMotion();
            motion.trainTravel = other.tickedThisTick()
                    ? other.trainTravel
                    : (motion.ahead.level() != this.level() ? Math.abs(motion.trainSpeed) : 0);

            if (motion.startedOnRails) {
                linkart$follow(cast, motion.ahead);
            } else {
                linkart$chase(cast, motion.ahead);
            }
        }

        if (LinkartConfiguration.chunkloading && linkart$getFollowing() != null) {
            if (linkart$getFollower() != null && !CartUtils.approximatelyZero(this.getDeltaMovement().length())) {
                ((ServerLevel) this.level()).getChunkSource().addTicketWithRadius(TicketType.PORTAL, this.chunkPosition(), LinkartConfiguration.chunkloadingRadius);
                LoadingCarts.getOrCreate((ServerLevel) this.level()).addCart(cast);
            } else {
                LoadingCarts.getOrCreate((ServerLevel) this.level()).removeCart(cast);
            }
        }
    }

    // The front cart runs at the train's speed and is otherwise vanilla.
    @Unique
    private void linkart$lead(AbstractMinecart cast) {
        CartMotion motion = this.linkart$motion;
        // Off the rails: left to vanilla
        if (!motion.startedOnRails) return;

        Vec3 facing = motion.facing != null ? motion.facing : CartUtils.towardsFirst(cast);
        if (facing == null) return;

        double speed = motion.trainSpeed != 0 ? motion.trainSpeed : linkart$hold();
        // Old minecart physics move a ridden cart three quarters of its speed
        double given = isVehicle() && !(cast.getBehavior() instanceof NewMinecartBehavior) ? speed / 0.75 : speed;
        setDeltaMovement(facing.x * given, getDeltaMovement().y, facing.z * given);
        motion.drive(speed);
    }

    // The speed that keeps a parked cart where it is, against a slope or its own engine.
    @Unique
    private double linkart$hold() {
        this.linkart$motion.staying = true;
        return this.linkart$motion.hold;
    }

    // Repeats the path of the cart ahead, which ticked first (see ServerLevelMixin), and closes the spacing error.
    @Unique
    private void linkart$follow(AbstractMinecart cast, AbstractMinecart ahead) {
        CartMotion motion = this.linkart$motion;
        CartMotion other = ahead.linkart$getMotion();
        boolean aheadMoved = other.tickedThisTick();
        boolean crossDim = cast.level() != ahead.level();
        PortalJoint joint = crossDim ? cast.linkart$getJointWith(ahead) : null;
        if (crossDim && joint == null) {
            linkart$unlink(cast, ahead);
            return;
        }

        double vertical = getDeltaMovement().y;
        // Track direction of travel
        Vec3 forward = motion.facing == null ? null : motion.direction > 0 ? motion.facing : motion.facing.reverse();

        boolean aheadOnRails = aheadMoved ? other.startedOnRails : (CartUtils.isOnRails(ahead) || ahead.linkart$isInPortalTransition());
        if (!aheadOnRails) {
            // Cart ahead has left the rails: carry on at train speed
            Vec3 aheadNow = crossDim ? joint.virtualPosition(cast, ahead, ahead.position()) : ahead.position();
            if (aheadNow == null) {
                linkart$unlink(cast, ahead);
                return;
            }
            Vec3 toAhead = position().vectorTo(aheadNow);

            if (toAhead.length() - LinkartConfiguration.distance - linkart$slack(ahead) > LinkartConfiguration.pathfindingDistance) {
                linkart$unlink(cast, ahead);
                return;
            }

            if (forward == null) forward = CartUtils.horizontal(toAhead);
            if (forward == null) return;

            double speed = Math.abs(motion.trainSpeed);
            setDeltaMovement(forward.x * speed, vertical, forward.z * speed);
            motion.drive(motion.trainSpeed);
            return;
        }

        // Spacing is measured between start-of-tick positions
        Vec3 rawAheadPos = aheadMoved ? other.start : ahead.position();
        Vec3 aheadPos = crossDim ? joint.virtualPosition(cast, ahead, rawAheadPos) : rawAheadPos;
        if (aheadPos == null) {
            linkart$unlink(cast, ahead);
            return;
        }
        Vec3 toAhead = position().vectorTo(aheadPos);
        double gap = toAhead.length();
        double error = gap - LinkartConfiguration.distance;

        if (error > LinkartConfiguration.pathfindingDistance) {
            linkart$unlink(cast, ahead);
            return;
        }

        Vec3 towards = CartUtils.horizontal(toAhead);
        if (forward == null) forward = towards;

        if (forward == null) {
            // No direction to go by
            setDeltaMovement(0, vertical, 0);
            motion.drive(0);
            return;
        }

        if (towards == null) {
            error = -LinkartConfiguration.distance;
        } else if (motion.facing != null && forward.dot(towards) < 0.1) {
            // The cart ahead is not ahead along the track
            Vec3 rawAheadFacing = aheadMoved ? other.startFacing : other.facing;
            Vec3 aheadFacing = crossDim ? joint.virtualDirection(cast, ahead, rawAheadFacing) : rawAheadFacing;

            if (aheadFacing != null && aheadFacing.dot(motion.facing) > 0.5) {
                // Same heading: we overshot it
                error = -gap - LinkartConfiguration.distance;
            } else {
                // Hairpin: straight-line distance means nothing
                error = 0;
            }
        }

        // 3D error, horizontal travel
        double correction = gap > 1.0E-4 ? error * toAhead.horizontalDistance() / gap : error;
        double travel = aheadMoved
                ? motion.direction * other.travelled
                : (crossDim ? Math.abs(motion.trainSpeed) : 0);
        // A cart leaving the rails overshoots its speed that tick
        if (aheadMoved && (!CartUtils.isOnRails(ahead) || ahead.linkart$isInPortalTransition())) {
            travel = Math.min(travel, Math.abs(motion.trainSpeed));
        }

        double target;
        boolean placing = false;
        if (travel > 1.0E-3 || Math.abs(motion.trainSpeed) > 1.0E-3) {
            // Under way: wait rather than back up, which oscillates on powered rails
            target = Math.max(travel + correction, 0);
        } else {
            // A parked train leaves small spacing errors alone
            placing = Math.abs(correction) > 0.08;
            target = travel + (placing ? correction : 0);
            if (!placing && Math.abs(travel) < 1.0E-4) target += motion.direction * linkart$hold();
        }

        double speed = Math.abs(target);
        // Old minecart physics move a ridden cart three quarters of its speed
        if (isVehicle() && !(cast.getBehavior() instanceof NewMinecartBehavior)) speed /= 0.75;

        if (speed < 1.0E-4) {
            setDeltaMovement(0, vertical, 0);
            motion.drive(0);
            return;
        }

        Vec3 steer = target > 0 ? forward : forward.reverse();
        // Tie-break if the rail was turned under a parked cart
        if (towards != null) steer = steer.add(towards.scale(target > 0 ? 0.25 : -0.25)).normalize();

        setDeltaMovement(steer.x * speed, vertical, steer.z * speed);
        motion.drive(motion.direction * target);
        // Parked: repositioning is not drive
        if (motion.trainSpeed == 0 && (placing || Math.abs(travel) >= 1.0E-4)) motion.mode = CartMotion.Mode.SLAVED;
        // Lift the speed limit only to catch up. Doubled, as some carts get a share of their limit
        if (error > 0.05) motion.speedCap = speed * 2 + 0.5;
    }

    // Off the rails: head straight for the cart ahead and stay a space behind it.
    @Unique
    private void linkart$chase(AbstractMinecart cast, AbstractMinecart ahead) {
        CartMotion motion = this.linkart$motion;
        Vec3 aheadPos = ahead.position();
        if (cast.level() != ahead.level()) {
            PortalJoint joint = cast.linkart$getJointWith(ahead);
            aheadPos = joint != null ? joint.virtualPosition(cast, ahead, aheadPos) : null;
            if (aheadPos == null) {
                linkart$unlink(cast, ahead);
                return;
            }
        }
        Vec3 toAhead = position().vectorTo(aheadPos);
        double distance = Math.max(toAhead.length() - LinkartConfiguration.distance, 0);

        if (distance - linkart$slack(ahead) > LinkartConfiguration.pathfindingDistance) {
            linkart$unlink(cast, ahead);
            return;
        }

        motion.mode = CartMotion.Mode.SLAVED;

        if (distance <= 0 && (ahead.onGround() || CartUtils.isOnRails(ahead))) {
            // Next to a landed cart: fall freely and move apart sideways rather than hover above it
            double horizontalGap = toAhead.horizontalDistance();
            double room = Math.min(LinkartConfiguration.distance - horizontalGap, 0.3);
            Vec3 away;
            if (horizontalGap > 0.05) away = CartUtils.horizontal(toAhead.reverse());
            else if (motion.facing == null) away = new Vec3(1, 0, 0);
            else away = motion.direction > 0 ? motion.facing.reverse() : motion.facing;

            if (room < 0.02 || away == null) {
                room = 0;
                away = Vec3.ZERO;
            }

            setDeltaMovement(away.x * room, getDeltaMovement().y, away.z * room);
            motion.speedCap = room * 2 + 0.5;
            return;
        }

        // Go slower (1.0->0.8) the closer (1->0) we are
        double speed = distance <= 1 ? distance * (0.8 + 0.2 * distance) : distance;
        setDeltaMovement(toAhead.normalize().scale(speed));
        motion.speedCap = speed * 2 + 0.5;
    }

    // Extra gap allowed off the rails: a cart covers up to twice its speed the tick it leaves them.
    @Unique
    private double linkart$slack(AbstractMinecart ahead) {
        return 2 * Math.max(ahead.getDeltaMovement().length(), Math.abs(this.linkart$motion.trainSpeed));
    }

    // The follower of the two holds the link item
    @Unique
    private void linkart$unlink(AbstractMinecart cast, AbstractMinecart ahead) {
        CartUtils.unlinkFromParent(ahead == linkart$getFollowing() ? cast : ahead);
    }

    @Inject(at = @At("RETURN"), method = "tick")
    private void linkart$finishTick(CallbackInfo ci) {
        if (level().isClientSide() || isRemoved()) return;
        AbstractMinecart cast = (AbstractMinecart) (Object) this;
        CartMotion motion = this.linkart$motion;
        boolean moved = motion.plannedThisTick() && motion.tickedThisTick();

        motion.finish(CartUtils.towardsFirst(cast));
        if (moved && motion.startFacing != null && motion.facing != null && motion.startFacing.dot(motion.facing) < 0.99) {
            if (motion.thrust.lengthSqr() > 1.0E-6) {
                double along = motion.thrust.x * motion.startFacing.x + motion.thrust.z * motion.startFacing.z;
                if (Math.abs(along) > 1.0E-6) {
                    motion.thrust = motion.facing.scale(Math.copySign(motion.thrust.horizontalDistance(), along));
                }
            }
            if (!CartUtils.BETTER_MINECART_WITH_FURNACE && cast instanceof MinecartFurnace furnace && furnace.push.horizontalDistanceSqr() > 1.0E-4) {
                double along = furnace.push.x * motion.startFacing.x + furnace.push.z * motion.startFacing.z;
                if (Math.abs(along) > 1.0E-6) {
                    furnace.push = motion.facing.scale(Math.copySign(furnace.push.horizontalDistance(), along));
                }
            }
        }
        if (!motion.plannedThisTick() && !Double.isNaN(linkart$speedAlone)) {
            Vec3 velocity = getDeltaMovement();
            double speed = velocity.horizontalDistance();
            double most = linkart$speedAlone + LinkartConfiguration.trainMaxAcceleration;
            if (speed > most) setDeltaMovement(velocity.x * most / speed, velocity.y, velocity.z * most / speed);
            linkart$speedAlone = Math.min(speed, most);
        }
        if (!moved) return;

        // Whatever speed a cart that was to stay still has left gets cancelled next tick
        Vec3 velocity = getDeltaMovement();
        double left = motion.facing == null ? 0 : velocity.x * motion.facing.x + velocity.z * motion.facing.z;
        motion.hold = motion.staying ? motion.hold - left : 0;
        if (Math.abs(motion.hold) > 0.1) motion.hold = 0;

        if (motion.ahead == null) {
            motion.trainTravel = Math.min(Math.abs(motion.travelled), CartUtils.speedLimit(cast));
        }

        /*
        Vanilla only tells the client a cart has stopped when it slows down by itself. Stopped by its train, the cart
        would keep its last speed on the client, and its rolling sound with it
        */
        if (linkart$wasMoving && cast.getBehavior() instanceof NewMinecartBehavior behavior && behavior.lerpSteps.isEmpty()
                && getDeltaMovement().horizontalDistanceSqr() == 0) {
            behavior.lerpSteps.add(new NewMinecartBehavior.MinecartStep(position(), Vec3.ZERO, getYRot(), getXRot(), 1.0F));
        }

        // Sync every tick: vanilla's per-cart 3-tick sync lets linked carts drift apart on screen
        if (position().distanceToSqr(motion.start) > 1.0E-8) {
            this.needsSync = true;
        }

        linkart$strain(cast);
    }

    // Strain from bends and landings. Crashes show a tick later, in CartUtils.plan
    @Unique
    private void linkart$strain(AbstractMinecart cast) {
        CartMotion motion = this.linkart$motion;
        AbstractMinecart ahead = motion.ahead;

        // Quarter turns this tick, signed by direction. Rails turn in eighths of a circle; less is rounding
        double turn = 0;
        if (motion.startedOnRails && motion.startFacing != null && motion.facing != null) {
            double cross = motion.startFacing.x * motion.facing.z - motion.startFacing.z * motion.facing.x;
            turn = Math.copySign(Math.acos(Math.clamp(motion.startFacing.dot(motion.facing), -1.0, 1.0)) / (Math.PI / 2), cross);
            if (Math.abs(turn) < 0.1) turn = 0;
        }
        // A bend can span ticks: turns the same way add up
        motion.bend = turn * motion.bend > 0 ? motion.bend + turn : turn;

        if (motion.startedAirborne && (onGround() || CartUtils.isOnRails(cast))) {
            double speed = motion.start.distanceTo(position());

            if (ahead != null) {
                CartUtils.strain(ahead, cast, speed);
            } else {
                // The front cart strains the cart behind it
                AbstractMinecart behind = CartUtils.behind(cast, motion.direction);
                if (behind != null) CartUtils.strain(cast, behind, speed);
            }
        } else if (ahead != null) {
            // A quarter turn or more is a full bend. At the front cart's speed, not this cart's
            CartUtils.strain(ahead, cast, motion.trainTravel * Math.min(Math.abs(motion.bend), 1));
        }
    }

    // Raises the speed limit to speedCap when set
    @Inject(at = @At("RETURN"), method = "getMaxSpeed", cancellable = true)
    private void linkart$liftSpeedCap(ServerLevel level, CallbackInfoReturnable<Double> cir) {
        if (linkart$motion.speedCap > cir.getReturnValue() && ((AbstractMinecart) (Object) this).getBehavior() instanceof NewMinecartBehavior) {
            cir.setReturnValue(linkart$motion.speedCap);
        }
    }

    // for experimental physics
    @WrapMethod(method = "makeStepAlongTrack")
    private double linkart$stepWithin(BlockPos pos, RailShape shape, double movementLeft, Operation<Double> original) {
        CartMotion motion = this.linkart$motion;
        if (Double.isNaN(motion.left)) return original.call(pos, shape, movementLeft);

        double step = Math.min(movementLeft, motion.left);
        double rest = original.call(pos, shape, step);
        motion.left -= step - rest;
        return rest;
    }

    // for old minecart physics
    @WrapMethod(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V")
    private void linkart$moveWithin(MoverType type, Vec3 delta, Operation<Void> original) {
        double length = delta.horizontalDistance();
        boolean old = !(((AbstractMinecart) (Object) this).getBehavior() instanceof NewMinecartBehavior);
        original.call(type, old && type == MoverType.SELF && length > linkart$motion.left ? delta.scale(linkart$motion.left / length) : delta);
    }

    @ModifyArg(method = "comeOffTrack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;scale(D)Lnet/minecraft/world/phys/Vec3;", ordinal = 0))
    private double linkart$noPortalGroundBrake(double factor) {
        return !level().isClientSide() && linkart$motion.plannedThisTick() && linkart$isInPortalTransition() ? 1.0 : factor;
    }

    @Inject(method = "getDismountLocationForPassenger", at = @At("HEAD"), cancellable = true)
    private void linkart$dismountSideways(LivingEntity passenger, CallbackInfoReturnable<Vec3> cir) {
        if (CartUtils.FLASH_CARTS) {
            return;
        }
        AbstractMinecart cast = (AbstractMinecart) (Object) this;
        if (!linkart$hasAnyLink() && !(cast.getBehavior() instanceof NewMinecartBehavior)) {
            return;
        }

        Direction dir = linkart$dismountDirection(cast);
        if (dir.getAxis() == Direction.Axis.Y) {
            return;
        }

        Direction right = dir.getClockWise();
        Direction left = right.getOpposite();
        Direction back = dir.getOpposite();
        int[][] sideOffsets = new int[][]{
                {right.getStepX(), right.getStepZ()},
                {left.getStepX(), left.getStepZ()},
                {back.getStepX() + right.getStepX(), back.getStepZ() + right.getStepZ()},
                {back.getStepX() + left.getStepX(), back.getStepZ() + left.getStepZ()},
                {dir.getStepX() + right.getStepX(), dir.getStepZ() + right.getStepZ()},
                {dir.getStepX() + left.getStepX(), dir.getStepZ() + left.getStepZ()}
        };

        BlockPos basePos = blockPosition();
        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
        Level level = level();

        for (Pose pose : passenger.getDismountPoses()) {
            ImmutableList<Integer> heights = POSE_DISMOUNT_HEIGHTS.get(pose);
            if (heights == null) {
                continue;
            }
            EntityDimensions dimensions = passenger.getDimensions(pose);
            float halfWidth = Math.min(dimensions.width(), 1.0F) / 2.0F;
            AABB localBox = new AABB(-halfWidth, 0.0, -halfWidth, halfWidth, dimensions.height(), halfWidth);

            for (int yOffset : heights) {
                for (int[] offset : sideOffsets) {
                    mutablePos.set(basePos.getX() + offset[0], basePos.getY() + yOffset, basePos.getZ() + offset[1]);
                    double floorHeight = level.getBlockFloorHeight(
                            DismountHelper.nonClimbableShape(level, mutablePos),
                            () -> DismountHelper.nonClimbableShape(level, mutablePos.below())
                    );
                    if (!DismountHelper.isBlockFloorValid(floorHeight)) {
                        continue;
                    }
                    Vec3 target = Vec3.upFromBottomCenterOf(mutablePos, floorHeight);
                    if (DismountHelper.canDismountTo(level, passenger, localBox.move(target))) {
                        passenger.setPose(pose);
                        cir.setReturnValue(target);
                        return;
                    }
                }
            }
        }
    }

    @Unique
    private Direction linkart$dismountDirection(AbstractMinecart cast) {
        Vec3 mv = getDeltaMovement();
        if (mv.horizontalDistanceSqr() > 1.0E-6) {
            return Direction.getApproximateNearest(mv.x, 0.0, mv.z);
        }

        if (linkart$motion.facing != null) {
            Vec3 forward = linkart$motion.direction >= 0 ? linkart$motion.facing : linkart$motion.facing.reverse();
            if (forward.horizontalDistanceSqr() > 1.0E-6) {
                return Direction.getApproximateNearest(forward.x, 0.0, forward.z);
            }
        }

        Level level = level();
        BlockPos railPos = blockPosition();
        BlockState state = level.getBlockState(railPos);
        if (!(state.getBlock() instanceof BaseRailBlock)) {
            state = level.getBlockState(railPos.below());
        }
        if (state.getBlock() instanceof BaseRailBlock rail) {
            RailShape shape = state.getValue(rail.getShapeProperty());
            switch (shape) {
                case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> {
                    return Direction.NORTH;
                }
                case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> {
                    return Direction.EAST;
                }
                default -> {
                }
            }
        }

        if (cast.getBehavior() instanceof NewMinecartBehavior) {
            return cast.getDirection().getClockWise();
        }

        return cast.getMotionDirection();
    }

    @Inject(at = @At("HEAD"), method = "push(Lnet/minecraft/world/entity/Entity;)V", cancellable = true)
    void onPushAway(Entity entity, CallbackInfo ci) {
        if (!CollisionUtils.shouldCollide(this, entity)) ci.cancel();
    }

    @Inject(at = @At("HEAD"), method = "canCollideWith", cancellable = true)
    private void linkart$noCollideLinked(Entity other, CallbackInfoReturnable<Boolean> cir) {
        if ((linkart$isInPortalTransition() || (other instanceof AbstractMinecart m && m.linkart$isInPortalTransition()))
                && !CollisionUtils.shouldCollide(this, other)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(at = @At("RETURN"), method = "addAdditionalSaveData")
    private void linkart$addAdditionalSaveData(ValueOutput compoundTag, CallbackInfo ci) {
        compoundTag.storeNullable("LK-Following", UUIDUtil.CODEC, linkart$followingUUID);
        compoundTag.storeNullable("LK-Follower", UUIDUtil.CODEC, linkart$followerUUID);
        compoundTag.storeNullable("LK-FollowingJoint", PortalJoint.CODEC, linkart$followingJoint);
        compoundTag.storeNullable("LK-FollowerJoint", PortalJoint.CODEC, linkart$followerJoint);
        compoundTag.storeNullable("LK-Facing", Vec3.CODEC, linkart$motion.facing);
        if(!this.linkart$getLinkItem().isEmpty()) {
            compoundTag.store("LK-ItemStack", ItemStack.CODEC, this.linkart$getLinkItem());
        }
    }

    @Inject(at = @At("RETURN"), method = "readAdditionalSaveData")
    private void linkart$readAdditionalSaveData(ValueInput compoundTag, CallbackInfo ci) {
        linkart$followingUUID = compoundTag.read("LK-Following", UUIDUtil.CODEC).orElse(null);
        linkart$followerUUID = compoundTag.read("LK-Follower", UUIDUtil.CODEC).orElse(null);
        linkart$followingJoint = compoundTag.read("LK-FollowingJoint", PortalJoint.CODEC).orElse(null);
        linkart$followerJoint = compoundTag.read("LK-FollowerJoint", PortalJoint.CODEC).orElse(null);
        linkart$motion.facing = compoundTag.read("LK-Facing", Vec3.CODEC).orElse(null);
        this.linkart$setLinkItem(compoundTag.read("LK-ItemStack", ItemStack.OPTIONAL_CODEC).orElse(ItemStack.EMPTY));
    }

    @Override
    public AbstractMinecart linkart$getFollowing() {
        // An unloaded cart comes back as a new entity; a destroyed one is kept until its link is undone
        if (linkart$following != null && linkart$following.isRemoved() && !linkart$following.getRemovalReason().shouldDestroy()) linkart$following = null;
        if (linkart$following == null && linkart$followingUUID != null && this.level() instanceof ServerLevel serverLevel) {
            Entity found = serverLevel.getEntity(linkart$followingUUID);
            if (found == null && linkart$followingJoint != null) {
                ResourceKey<Level> otherDim = linkart$followingJoint.otherDimension(serverLevel.dimension());
                ServerLevel otherLevel = otherDim != null ? serverLevel.getServer().getLevel(otherDim) : null;
                if (otherLevel != null) found = otherLevel.getEntity(linkart$followingUUID);
            }
            if (found instanceof AbstractMinecart minecart) {
                linkart$following = minecart;
            }
        }
        return linkart$following;
    }

    @Override
    public void linkart$setFollowing(AbstractMinecart following) {
        this.linkart$following = following;
        this.linkart$followingUUID = following != null ? following.getUUID() : null;
        // Facing is relative to the chain's first cart
        if (following != null) this.linkart$motion.facing = null;
    }

    @Override
    public void linkart$setFollowingRaw(@Nullable AbstractMinecart following) {
        this.linkart$following = following;
        this.linkart$followingUUID = following != null ? following.getUUID() : null;
    }

    @Override
    public AbstractMinecart linkart$getFollower() {
        if (linkart$follower != null && linkart$follower.isRemoved() && !linkart$follower.getRemovalReason().shouldDestroy()) linkart$follower = null;
        if (linkart$follower == null && linkart$followerUUID != null && this.level() instanceof ServerLevel serverLevel) {
            Entity found = serverLevel.getEntity(linkart$followerUUID);
            if (found == null && linkart$followerJoint != null) {
                ResourceKey<Level> otherDim = linkart$followerJoint.otherDimension(serverLevel.dimension());
                ServerLevel otherLevel = otherDim != null ? serverLevel.getServer().getLevel(otherDim) : null;
                if (otherLevel != null) found = otherLevel.getEntity(linkart$followerUUID);
            }
            if (found instanceof AbstractMinecart minecart) {
                linkart$follower = minecart;
            }
        }
        return linkart$follower;
    }

    @Override
    public void linkart$setFollower(AbstractMinecart follower) {
        this.linkart$follower = follower;
        this.linkart$followerUUID = follower != null ? follower.getUUID() : null;
    }

    @Override
    public @Nullable PortalJoint linkart$getFollowingJoint() {
        return linkart$followingJoint;
    }

    @Override
    public void linkart$setFollowingJoint(@Nullable PortalJoint joint) {
        this.linkart$followingJoint = joint;
    }

    @Override
    public @Nullable PortalJoint linkart$getFollowerJoint() {
        return linkart$followerJoint;
    }

    @Override
    public void linkart$setFollowerJoint(@Nullable PortalJoint joint) {
        this.linkart$followerJoint = joint;
    }

    @Override
    public @Nullable PortalJoint linkart$getJointWith(AbstractMinecart other) {
        if (other == linkart$getFollowing()) return linkart$followingJoint;
        if (other == linkart$getFollower()) return linkart$followerJoint;
        return null;
    }

    @Override
    public boolean linkart$hasAnyLink() {
        return linkart$followingUUID != null || linkart$followerUUID != null
                || linkart$following != null || linkart$follower != null;
    }

    @Override
    public void linkart$startPortalExitGrace(Vec3 exitOrigin) {
        this.linkart$portalExitGrace = 10;
        this.linkart$portalExitOrigin = exitOrigin;
    }

    @Override
    public boolean linkart$isInPortalTransition() {
        if (level().isClientSide()) return false;
        if (level().getBlockState(blockPosition()).getBlock() instanceof NetherPortalBlock) return true;
        if (PortalUtils.isNetherPortal(this, level())) return true;
        if (linkart$portalExitGrace > 0 && linkart$portalExitOrigin != null
                && position().distanceToSqr(linkart$portalExitOrigin) <= 2.25) {
            return true;
        }
        if (linkart$followingJoint != null) {
            Vec3 local = linkart$followingJoint.localPortal(level().dimension());
            if (local != null && position().distanceToSqr(local) <= 2.25) return true;
        }
        if (linkart$followerJoint != null) {
            Vec3 local = linkart$followerJoint.localPortal(level().dimension());
            if (local != null && position().distanceToSqr(local) <= 2.25) return true;
        }
        Vec3 facing = linkart$motion.facing;
        if (facing != null) {
            Vec3 dir = linkart$motion.direction >= 0 ? facing : facing.reverse();
            BlockPos aheadPos = BlockPos.containing(position().add(dir.scale(0.6)));
            if (level().getBlockState(aheadPos).getBlock() instanceof NetherPortalBlock) return true;
        }
        return false;
    }

    @Override
    public ItemStack linkart$getLinkItem() {
        return linkart$itemStack;
    }

    @Override
    public void linkart$setLinkItem(ItemStack linkItem) {
        this.linkart$itemStack = linkItem == null ? ItemStack.EMPTY : linkItem;
    }

    @Override
    public CartMotion linkart$getMotion() {
        return linkart$motion;
    }
}
