package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.MiningFatigueProbe.Verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The probe behind {@link FailsafeType#MINING_FATIGUE}. Three properties carry the
 * detector: it reports while the effect is there rather than on the edge, it reports
 * the moment it goes away, and once the caller says it has reacted it stays quiet
 * until that reaction is actually over.
 */
class MiningFatigueProbeTest {

    private static final long T0 = 100_000L;

    @Test
    void a_clean_player_stays_quiet() {
        MiningFatigueProbe p = new MiningFatigueProbe();
        assertEquals(Verdict.QUIET, p.observe(false, T0));
        assertEquals(Verdict.QUIET, p.observe(false, T0 + 50));
    }

    @Test
    void the_effect_appearing_is_reported() {
        assertEquals(Verdict.PRESENT, new MiningFatigueProbe().observe(true, T0));
    }

    @Test
    void the_effect_is_reported_every_tick_until_the_caller_reacts() {
        // Level, not edge, and deliberately: the reaction can outlive the rising
        // edge by minutes, so the tick on which the caller is ready to look again
        // is never an edge — the effect has been on the player the whole time. An
        // edge-triggered probe would answer QUIET there and let the module resume
        // mining under a debuff somebody applied on purpose.
        MiningFatigueProbe p = new MiningFatigueProbe();
        p.observe(true, T0);
        assertEquals(Verdict.PRESENT, p.observe(true, T0 + 50));
        assertEquals(Verdict.PRESENT, p.observe(true, T0 + 100));
    }

    @Test
    void the_effect_going_away_is_reported_exactly_once() {
        // CLEARED is what withdraws the suspicion. Repeating it every quiet tick
        // afterwards would withdraw suspicions this detector never raised — the
        // arbiter's withdraw() is keyed by type, and a stray one arriving while a
        // fresh episode was pending would erase it.
        MiningFatigueProbe p = new MiningFatigueProbe();
        p.observe(true, T0);
        assertEquals(Verdict.CLEARED, p.observe(false, T0 + 50));
        assertEquals(Verdict.QUIET, p.observe(false, T0 + 100));
    }

    @Test
    void a_handled_episode_stays_quiet_until_the_reaction_is_over() {
        // Without this the commit that starts a pause clears the arbiter, the very
        // next tick raises the same suspicion again, and a handful of commits
        // inside the escalation window — about a second, at the default react
        // delay — would promote a thirty-second pause into a shutdown.
        MiningFatigueProbe p = new MiningFatigueProbe();
        p.observe(true, T0);
        p.handled(T0 + 30_000);
        assertEquals(Verdict.QUIET, p.observe(true, T0 + 1));
        assertEquals(Verdict.QUIET, p.observe(true, T0 + 29_999));
    }

    @Test
    void a_handled_episode_is_reported_again_once_the_reaction_is_over() {
        // The pause expired and the debuff is still on the player: mining must not
        // simply resume under it.
        MiningFatigueProbe p = new MiningFatigueProbe();
        p.observe(true, T0);
        p.handled(T0 + 30_000);
        assertEquals(Verdict.PRESENT, p.observe(true, T0 + 30_000));
        assertEquals(Verdict.PRESENT, p.observe(true, T0 + 30_050),
            "and it keeps reporting until the caller reacts again");
    }

    @Test
    void a_reaction_that_serves_no_pause_stays_quiet_for_the_whole_episode() {
        // AlertOnly reports and keeps mining, so there is no moment in time when it
        // is "over" and nothing to re-arm at. Re-arming anyway would repeat the
        // same chat line and the same Discord notification every react delay for
        // the effect's full duration — minutes of it.
        MiningFatigueProbe p = new MiningFatigueProbe();
        p.observe(true, T0);
        p.handled(MiningFatigueProbe.UNTIL_CLEARED);
        assertEquals(Verdict.QUIET, p.observe(true, T0 + 60_000));
        assertEquals(Verdict.QUIET, p.observe(true, T0 + 3_600_000));
    }

    @Test
    void the_effect_going_away_ends_the_handled_episode() {
        MiningFatigueProbe p = new MiningFatigueProbe();
        p.observe(true, T0);
        p.handled(MiningFatigueProbe.UNTIL_CLEARED);
        assertEquals(Verdict.CLEARED, p.observe(false, T0 + 60_000));
        assertEquals(Verdict.PRESENT, p.observe(true, T0 + 60_050),
            "a fresh episode is news again however the last one was handled");
    }

    @Test
    void reset_forgets_the_effect_and_the_episode() {
        // reset() runs on deactivate and on a disconnect. A leftover "present"
        // would make the first tick of the next session read as a falling edge and
        // withdraw a suspicion belonging to it; a leftover latch would swallow the
        // first real episode of that session.
        MiningFatigueProbe p = new MiningFatigueProbe();
        p.observe(true, T0);
        p.handled(MiningFatigueProbe.UNTIL_CLEARED);
        p.reset();
        assertEquals(Verdict.QUIET, p.observe(false, T0 + 50));
        assertEquals(Verdict.PRESENT, p.observe(true, T0 + 100));
    }
}
