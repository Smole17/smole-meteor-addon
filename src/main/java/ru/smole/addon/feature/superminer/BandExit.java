package ru.smole.addon.feature.superminer;

/**
 * Why the miner left a mining band, and whether that reason writes the band off.
 *
 * <p>Four things end a band and they are not the same kind of statement, which is
 * the distinction the 2026-08-04 regression lost. {@link #CLEARED} is a statement
 * about the BAND — enough of it is gone, the remnant is deliberately abandoned, and
 * because remnants pile up ABOVE a miner that only ever works downward and cannot
 * climb (ladder ascent and layer ascent are both tombstoned), the band must never be
 * offered again. The other three are statements about WHERE THE BODY WAS STANDING:
 * nothing within arm's reach, no break in five seconds of walking, a scan that came
 * back empty. A body can walk. None of those says anything about the other four
 * hundred blocks of the band across the box.
 *
 * <p>Collapsing all four into one write-off is what the field log caught:
 * {@code layer 1/7 19%/40 ret1} — a band 81% intact, retired against a threshold of
 * 40 by three seconds of local starvation, never mined again. Seven bands of that
 * empties the whole mine into {@code exhausted} in about twenty seconds, and what is
 * left behind is a scatter of stragglers, which is what drops the sweep's candidate
 * pool under {@code LOCAL_MASS_MIN} and turns the lawnmower into the one-block-at-a-
 * time pecking the session was reported for.
 *
 * <p>A positional exit still has to break its own loop — the band it just left holds
 * mass and sits nearest, so the picker would take it straight back and starve again.
 * That is the relocation cooldown's job, not the write-off's; see
 * {@link LayerClearPolicy#pickable}.
 */
public enum BandExit {

    /** {@code layer-clear-percent} is satisfied and nothing is workable in reach. */
    CLEARED("clear", true),
    /** The band holds no mineable in-list block anywhere in the box. */
    EMPTY("empty", false),
    /** Nothing workable within reach for the starvation window. */
    STARVED("starved", false),
    /** A whole trek window of WALKING ticks in the band without a single break. */
    TREKKED("trek", false);

    private final String label;
    private final boolean writesOff;

    BandExit(String label, boolean writesOff) {
        this.label = label;
        this.writesOff = writesOff;
    }

    /** Short name for the {@code layer} diagnostics token. */
    public String label() {
        return label;
    }

    /** Whether leaving the band for this reason retires it permanently. */
    public boolean writesOff() {
        return writesOff;
    }
}
