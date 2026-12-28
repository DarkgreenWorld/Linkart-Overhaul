package com.darkgreen_world.linkart.utility;

import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

//Per-tick state of a linked cart.
public class CartMotion {

    public enum Mode {
        FREE,
        DRIVEN,
        SLAVED
    }


    private static long clock;

    /** Horizontal unit vector along the track at the cart, pointing towards the first cart of the chain. */
    public @Nullable Vec3 facing;

    /** The cart to follow this tick, or null for the cart at the front. */
    public @Nullable AbstractMinecart ahead;
    /** Which way the train is going this tick: 1 towards the first cart of the chain, -1 towards the last. */
    public int direction = 1;
    /** The speed of the train this tick. */
    public double trainSpeed;
    /** How far the front cart went this tick, capped at its speed limit. */
    public double trainTravel;
    /** Whether this cart is at the front this tick. */
    public boolean leading;
    /** How many carts come after this one this tick. */
    public int trailing;

    public Mode mode = Mode.FREE;
    /** Speed the cart was given this tick. */
    public double commanded;
    /** Speed limit override for this tick. */
    public double speedCap;
    /** Speed that keeps the cart in place: the opposite of what its own tick adds, on a slope for one. */
    public double hold;
    /** Whether the cart was only being kept in place this tick. */
    public boolean staying;
    /** How much further the cart may go this tick, or NaN for no limit. */
    public double left = Double.NaN;
    /** Quarter turns so far in the bend the cart is in, signed by direction. */
    public double bend;
    /** The push a furnace minecart's engine gave in its last tick, for its train to share out. */
    public Vec3 thrust = Vec3.ZERO;
    /** What other entities' shoves have added since the cart's last tick, kept out of its velocity. */
    public Vec3 pushed = Vec3.ZERO;

    /** Position at the start of the tick. */
    public @Nullable Vec3 start;
    /** Facing at the start of the tick. */
    public @Nullable Vec3 startFacing;
    public boolean startedOnRails;
    /** Neither on rails nor on the ground at the start of the tick. */
    public boolean startedAirborne;
    /** Distance covered along the track this tick. */
    public double travelled;

    private long plannedAt = -1;
    private long tickedAt = -1;
    private boolean recording;
    private double path;
    private @Nullable Vec3 firstDirection;
    private @Nullable Vec3 lastDirection;

    /** Called once per level tick, before any cart moves. */
    public static void advanceClock() {
        clock++;
    }

    public void assign(@Nullable AbstractMinecart ahead, int direction, double trainSpeed, int trailing) {
        this.plannedAt = clock;
        this.ahead = ahead;
        this.leading = ahead == null;
        this.trailing = trailing;
        this.direction = direction;
        this.trainSpeed = trainSpeed;
        this.mode = Mode.FREE;
        this.commanded = 0;
        this.speedCap = 0;
        this.left = Double.NaN;
        this.pushed = Vec3.ZERO;
    }

    /** Whether the cart's train has been planned in the current level tick. */
    public boolean plannedThisTick() {
        return this.plannedAt == clock;
    }

    public void begin(Vec3 position, boolean onRails, boolean airborne) {
        this.tickedAt = clock;
        this.start = position;
        this.startFacing = this.facing;
        this.startedOnRails = onRails;
        this.startedAirborne = airborne;
        this.staying = false;
        this.recording = true;
        this.thrust = Vec3.ZERO;
        this.path = 0;
        this.firstDirection = null;
        this.lastDirection = null;
        this.travelled = 0;
    }

    /** Whether this cart has already started its tick in the current level tick. */
    public boolean tickedThisTick() {
        return this.tickedAt == clock && this.start != null;
    }

    public void drive(double speed) {
        this.commanded = speed;
        this.mode = Mode.DRIVEN;
    }

    /** Adds a move the cart made to its path. Whatever else puts it elsewhere, such as being set onto the rail, is no travel. */
    public void mark(Vec3 move) {
        if (!this.recording) return;

        double length = move.horizontalDistance();
        this.path += length;
        // Too short to tell the direction by
        if (length < 1.0E-4) return;

        this.lastDirection = new Vec3(move.x / length, 0, move.z / length);
        if (this.firstDirection == null) this.firstDirection = this.lastDirection;
    }

    /**
     * @param towardsFirst fallback for an unusable facing
     */
    public void finish(@Nullable Vec3 towardsFirst) {
        if (!this.recording) return;
        this.recording = false;

        // Over 128 in a tick is a teleport
        if (this.firstDirection == null || this.lastDirection == null || this.path > 128) {
            this.travelled = 0;
            return;
        }

        // facing is the track direction where this tick began
        double alignment = this.facing == null ? 0 : this.firstDirection.dot(this.facing);
        if (Math.abs(alignment) < 0.2 && towardsFirst != null) alignment = this.firstDirection.dot(towardsFirst);

        boolean forward = alignment >= 0;
        this.travelled = forward ? this.path : -this.path;
        this.facing = forward ? this.lastDirection : this.lastDirection.reverse();
    }

    /** The chain was reversed: everything that depends on its order flips. */
    public void reverse(@Nullable Vec3 facingBefore) {
        this.facing = facingBefore == null ? null : facingBefore.reverse();
        this.direction = -this.direction;
        this.trainSpeed = -this.trainSpeed;
        this.commanded = -this.commanded;
        this.hold = -this.hold;
    }

    public void copyPlanFrom(CartMotion old, float yRotDeltaDeg) {
        this.facing = old.facing == null ? null : PortalJoint.rotateY(old.facing, yRotDeltaDeg);
        this.ahead = old.ahead;
        this.direction = old.direction;
        this.trainSpeed = old.trainSpeed;
        this.trainTravel = old.trainTravel;
        this.leading = old.leading;
        this.trailing = old.trailing;
        this.mode = old.mode;
        this.commanded = old.commanded;
        this.speedCap = old.speedCap;
        this.hold = old.hold;
        this.staying = old.staying;
        this.left = old.left;
        this.plannedAt = old.plannedAt;
        // Teleport happens before behavior.tick() records travelled
        this.travelled = Math.abs(old.travelled) > 1.0E-4 ? old.travelled : old.commanded;
        this.tickedAt = -1;
        this.recording = false;
    }

    /** For a cart that is not part of a train. */
    public void clear() {
        this.facing = null;
        this.ahead = null;
        this.leading = false;
        this.plannedAt = -1;
        this.mode = Mode.FREE;
        this.commanded = 0;
        this.speedCap = 0;
        this.hold = 0;
        this.staying = false;
        this.left = Double.NaN;
        this.bend = 0;
        this.thrust = Vec3.ZERO;
        this.pushed = Vec3.ZERO;
        this.recording = false;
        this.travelled = 0;
    }
}
