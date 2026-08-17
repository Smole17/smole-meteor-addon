package ru.smole.addon.feature.superminer;

/**
 * Whether the body may walk itself down a layer.
 *
 * <p>Every vertical brake in the tree — {@link DescentDepthPolicy}, {@link LayerDwellPolicy},
 * {@link DigDownPolicy} — governs <em>breaking the block under the feet</em>, and they are
 * all combined once, in {@code DescentGovernor#floorAllowed}. That was the whole descent
 * story for as long as breaking the block underfoot was the only way down.
 *
 * <p><b>It stopped being the only way down on 2026-08-04.</b> {@link FloorScopePolicy}
 * re-opened the ring at {@code feet - 1} while the brakes hold the sinking column — correctly,
 * since breaking a block beside the body moves nobody. But the miner does not stand still: the
 * forward creep pushes it into the cell ahead the instant the face there breaks, and if the
 * ring exemption already took that cell's floor, the body steps off a one-block ledge and
 * lands a layer down. Nothing about that goes through a floor permission, because nothing
 * about it is a break.
 *
 * <p>The session that named this reads, for a solid second at a time:
 *
 * <pre>  depth 10/5 c100% | dwell 26/60 dw100% | fwd 100% | shape 4col dy 8/2/1/0  </pre>
 *
 * <p>Both brakes engaged on every single tick of the window, the cap's own readout at twice
 * its limit and still climbing a layer a second, and three quarters of the harvest below the
 * feet. The brakes were not failing to fire — they were firing at something that had stopped
 * being the descent.
 *
 * <p><b>This is a PACE, not a permission, and that distinction cost a round.</b> The first
 * version asked {@code DescentGovernor#floorAllowed} — the same combined permission the
 * sinking column obeys. It reads {@code c100% dw100%} for whole windows at a time in a dense
 * mine (the cap holds at any depth past its limit while mass remains above), so past the cap
 * the body was barred from stepping down <em>at all</em>. The field report was immediate and
 * exact: the miner "became afraid to step down and worked around it every way it could".
 *
 * <p>Which is fair, because a step down was never the bug. Dropping a block is ordinary
 * mining, and a miner that refuses to is not being careful, it is being broken in a new
 * direction. What was wrong was doing it <em>every second, indefinitely</em> — the body
 * outrunning by three times the rate the operator configured for descent.
 *
 * <p>So the rule is the rate the operator already set. The body may take a step down once the
 * layer it is standing on has been worked for {@code layer-dwell-ticks} — the same clock, the
 * same knob, and the same meaning ("work a layer before dropping to the next") that
 * {@link LayerDwellPolicy} applies to the sinking column. Nothing here can bar the body
 * forever: standing still is always enough to earn the step, so no depth, no cap state and no
 * shape of terrain can produce the sidling.
 *
 * <p>The gate is deliberately on the BODY and not on the ring: refusing to mine the ring is
 * what bored the 1x2 corridor (see {@link FloorScopePolicy}), and the ring is not the problem
 * — walking into it three times a second is.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the world probe that produces
 * {@code groundAhead} stays in the state machine.
 */
public final class StepDownPolicy {

    private StepDownPolicy() {}

    /**
     * How far ahead of the body centre, in blocks, the footing probe samples.
     *
     * <p>Bounded on both sides. The player box is 0.6 wide, so anything shorter than its
     * 0.3 half-width samples the cell the body is standing in and can never see the pit in
     * front of it. Anything past a full block refuses the creep over ground the body is not
     * walking into this pass, and the creep is what earns the throughput
     * ({@code BPS ~ 20 x fwd%}) — a probe that cries ledge early costs real blocks.
     *
     * <p>0.8 sits a little ahead of the point the body actually starts to fall (its trailing
     * edge clears the supporting cell at centre 1.3), so the refusal lands a few ticks before
     * the drop rather than during it. Erring early is the right side to err on: a creep held
     * for four ticks costs four ticks, a layer lost costs the rest of the session's depth.
     */
    public static final double PROBE_AHEAD = 0.8;

    /**
     * How far off the body's heading a below-feet block still counts as under its path.
     *
     * <p>The head roams the sweep sector while the body creeps along it, so "where the body
     * is going" is a cone and not a bearing. Wider than the sector's own half-angle by a
     * margin, because the cost of guessing wide is a handful of floor blocks mined later and
     * the cost of guessing narrow is the body walking into a hole it dug at the edge.
     */
    public static final double PATH_CONE_DEG = 60.0;

    private static final double COS_PATH_CONE = Math.cos(Math.toRadians(PATH_CONE_DEG));

    /**
     * Whether a below-feet block lies under the path the body is walking.
     *
     * @param forwardComponent the block's horizontal offset from the body projected onto the
     *                         body's heading
     * @param horizontalDist   the length of that offset; a block in the player's own column
     *                         has none, and is {@link FloorScopePolicy}'s business, not this
     */
    public static boolean inPath(double forwardComponent, double horizontalDist) {
        if (horizontalDist < 1e-3) return false;
        return forwardComponent / horizontalDist >= COS_PATH_CONE;
    }

    /**
     * Whether the block forming the floor of a cell the body is walking toward may be mined.
     *
     * <p><b>This is where the pace belongs, and finding that out cost the second round.</b>
     * Holding the BODY back paces the descent perfectly and destroys the throughput doing it:
     * the creep is what keeps a face feeding the sweep, and the session that ran with the
     * body-side gate reads {@code ledge 19 fwd 0% -> 14 BPS} against {@code ledge 0 fwd 100%
     * -> 20 BPS}, window after window. The operator's word for it was that the miner could not
     * hold 20 BPS "because of the stops and the deliberating".
     *
     * <p>So do not stop the body — do not dig the hole it would stop at. While the dwell says
     * this layer is not finished, the floor along the body's path is simply not a candidate;
     * the sweep works the face at and above the feet, which is where the ~20 BPS comes from
     * anyway, and the body creeps across intact ground the whole time. When the dwell lifts —
     * on its clock, or the moment the layer is spent within reach — the path opens, the miner
     * takes the floor and steps down, and the clock restarts. Same pace, no pause.
     *
     * <p>Only the layer immediately under the feet, and only the path: the rest of the low
     * ring stays open exactly as {@link FloorScopePolicy} left it, so the breadth that fixed
     * the 1x2 corridor is untouched.
     *
     * @param inThePath     the block is one layer down and under the body's heading cone
     * @param dwellHolding  {@code DescentGovernor#dwelling} — the same brake, on the same
     *                      clock, that already governs the sinking column
     */
    public static boolean mayMineFooting(boolean inThePath, boolean dwellHolding) {
        return !inThePath || !dwellHolding;
    }

    /**
     * Whether the forward creep may push the body into the cell ahead — the backstop behind
     * {@link #mayMineFooting}, for a drop the miner did not dig itself.
     *
     * <p>With the path kept intact this should fire rarely; {@code ledge} on the diag line is
     * how often it did. A high count means terrain, not policy, and is the signal to widen
     * {@link #PATH_CONE_DEG} rather than to loosen the pace.
     *
     * @param groundAhead   the cell the body is walking into has solid footing under it — the
     *                      overwhelmingly common case, and one this must never charge for
     * @param dwellHolding  {@code DescentGovernor#dwelling}. Note this can never bar the body
     *                      for good: the dwell lifts on its own clock and lifts early when the
     *                      layer is spent. Round 1 gated on the depth CAP instead, which holds
     *                      indefinitely past its limit, and the miner spent the session sidling
     *                      around every one-block drop.
     */
    public static boolean mayAdvance(boolean groundAhead, boolean dwellHolding) {
        return groundAhead || !dwellHolding;
    }
}
