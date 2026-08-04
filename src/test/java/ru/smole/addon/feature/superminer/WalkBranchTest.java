package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WalkBranchTest {

    private static int[] counts() {
        return new int[WalkBranch.values().length];
    }

    @Test
    void empty_census_renders_as_dash() {
        assertEquals("-", WalkBranch.census(counts()));
    }

    @Test
    void biggest_branch_is_read_first() {
        int[] c = counts();
        c[WalkBranch.CREEP.ordinal()] = 8;
        c[WalkBranch.DIRECT.ordinal()] = 12;

        assertEquals("dir 12 creep 8", WalkBranch.census(c));
    }

    @Test
    void ties_break_by_declaration_order_so_the_render_is_stable() {
        int[] c = counts();
        c[WalkBranch.PATH.ordinal()] = 5;
        c[WalkBranch.TO_MINING.ordinal()] = 5;

        assertEquals("mine 5 path 5", WalkBranch.census(c));
    }

    @Test
    void a_short_or_null_array_degrades_instead_of_throwing() {
        assertEquals("-", WalkBranch.census(null));
        assertEquals("-", WalkBranch.census(new int[2]));
    }
}
