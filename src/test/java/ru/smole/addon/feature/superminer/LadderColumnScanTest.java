package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LadderColumnScanTest {

    private static LadderColumnScan.Cell cell(int x, int y, int z) {
        return new LadderColumnScan.Cell(x, y, z);
    }

    @Test
    void groups_contiguous_cells_into_one_column() {
        List<LadderColumnScan.Column> cols = LadderColumnScan.group(List.of(
            cell(5, 10, 7), cell(5, 11, 7), cell(5, 12, 7)));
        assertEquals(1, cols.size());
        assertEquals(new LadderColumnScan.Column(5, 7, 10, 12), cols.get(0));
    }

    @Test
    void unsorted_input_and_duplicates_are_handled() {
        List<LadderColumnScan.Column> cols = LadderColumnScan.group(List.of(
            cell(5, 12, 7), cell(5, 10, 7), cell(5, 11, 7), cell(5, 11, 7)));
        assertEquals(1, cols.size());
        assertEquals(new LadderColumnScan.Column(5, 7, 10, 12), cols.get(0));
    }

    @Test
    void a_gap_splits_the_column() {
        // A broken ladder (missing rung) is two columns — climbing the lower
        // run ends at the gap, which the dismount policy handles as "at top".
        List<LadderColumnScan.Column> cols = LadderColumnScan.group(List.of(
            cell(5, 10, 7), cell(5, 11, 7), cell(5, 13, 7), cell(5, 14, 7)));
        assertEquals(2, cols.size());
        assertTrue(cols.contains(new LadderColumnScan.Column(5, 7, 10, 11)));
        assertTrue(cols.contains(new LadderColumnScan.Column(5, 7, 13, 14)));
    }

    @Test
    void different_xz_are_different_columns() {
        List<LadderColumnScan.Column> cols = LadderColumnScan.group(List.of(
            cell(5, 10, 7), cell(6, 10, 7), cell(5, 10, 8)));
        assertEquals(3, cols.size());
    }

    @Test
    void nearest_picks_by_horizontal_distance() {
        LadderColumnScan.Column near = new LadderColumnScan.Column(2, 0, 10, 20);
        LadderColumnScan.Column far = new LadderColumnScan.Column(15, 0, 5, 30);
        LadderColumnScan.Column got = LadderColumnScan.nearest(
            List.of(far, near), 0.5, 0.5, c -> false);
        assertEquals(near, got);
    }

    @Test
    void excluded_columns_are_skipped() {
        LadderColumnScan.Column near = new LadderColumnScan.Column(2, 0, 10, 20);
        LadderColumnScan.Column far = new LadderColumnScan.Column(15, 0, 5, 30);
        LadderColumnScan.Column got = LadderColumnScan.nearest(
            List.of(far, near), 0.5, 0.5, c -> c == near);
        assertEquals(far, got);
    }

    @Test
    void empty_input_returns_no_columns_and_null_nearest() {
        assertTrue(LadderColumnScan.group(List.of()).isEmpty());
        assertNull(LadderColumnScan.nearest(List.of(), 0, 0, c -> false));
    }
}
