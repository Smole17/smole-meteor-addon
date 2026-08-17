package ru.smole.addon.pathfinder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import ru.smole.addon.feature.superminer.ClimbPolicy;

/**
 * What the body is about to walk into, measured from the world.
 *
 * <p>The adapter between the world and {@link ClimbPolicy}: it turns a
 * (feet, travel direction) pair into the three scalars the policy decides from,
 * and holds no decision of its own. That split is the same one the rest of the
 * miner uses — the policy stays pure and unit-testable, the world reads live
 * next to {@link MovementHelper}, which is where movement geometry belongs.
 *
 * <p>It exists because the model was applied in exactly one of the three places
 * that press the jump key. {@code Walker}'s obstacle branch measured the face
 * (roughly — see below); {@code PathExecutor} and the travel hop did not measure
 * it at all, and jumped at two-block walls as readily as at one-block steps.
 *
 * <p><b>Direction, not crosshair.</b> The probe takes the direction of TRAVEL.
 * Since steering became octant-quantised the body can be moving up to 180 degrees
 * away from where the head points, so a head-derived probe reads a column the body
 * is not entering — it both misses the face ahead and can commit a hop against a
 * wall off to one side.
 *
 * <p><b>Passability, not air.</b> Every cell test is {@link MovementHelper#canWalkThrough},
 * not {@code isAir}. {@code Walker} used to derive its rise from
 * {@code !frontState.isAir()}, so a torch or a plant in the travel column read as
 * a one-block step and earned a pointless hop, while a torch sitting on TOP of a
 * real step read as "landing blocked" and refused a legal one.
 */
public final class ClimbProbe {

    private ClimbProbe() {}

    /**
     * The face in front of the body.
     *
     * @param rise          how many blocks tall the obstacle in the travel column
     *                      is; 0 when the way is clear. Capped at
     *                      {@link ClimbPolicy#MAX_PROBE_RISE} + 1
     * @param landingClear  body-height space at the top of that obstacle — where
     *                      the player would end up
     * @param headroomClear body-height space above the player's own head at the
     *                      take-off. A two-high mined corridor leaves ~0.2 blocks
     *                      of rise before the head hits the ceiling, so the step
     *                      top is unreachable however long forward is held
     */
    public record Ahead(int rise, boolean landingClear, boolean headroomClear) {

        /** Convenience for the callers that only need "can this be climbed at all". */
        public boolean tooTall() {
            return rise > ClimbPolicy.MAX_CLIMB;
        }
    }

    /**
     * Nothing measured. Deliberately shaped so every consumer refuses: rise 0 is
     * not mountable, and no headroom kills the travel hop. A probe that cannot see
     * must not be the reason a jump is taken.
     */
    private static final Ahead UNKNOWN = new Ahead(0, false, false);

    /**
     * Measure the travel column in front of {@code feet}.
     *
     * @param feet   the block position of the player's FEET (the cell the feet
     *               occupy, so the floor is {@code feet.down()})
     * @param travel the horizontal direction the body is moving in
     */
    public static Ahead probe(Level world, BlockPos feet, Direction travel) {
        if (world == null) return UNKNOWN;

        BlockPos front = feet.relative(travel);
        int rise = ClimbPolicy.measureRise(
            h -> MovementHelper.canWalkThrough(world, front.above(h)),
            ClimbPolicy.MAX_PROBE_RISE);

        // Where the body would come to rest: the two cells above the face top. For
        // a clear column (rise 0) this reads the space we are about to walk into,
        // which is the honest answer to "is there room there" either way.
        boolean landingClear = MovementHelper.canWalkThrough(world, front.above(rise))
            && MovementHelper.canWalkThrough(world, front.above(rise + 1));

        // feet.up(1) is the player's own head cell and is clear by construction;
        // feet.up(2) is the ceiling a jump would bump into.
        boolean headroomClear = MovementHelper.canWalkThrough(world, feet.above(2));

        return new Ahead(rise, landingClear, headroomClear);
    }
}
