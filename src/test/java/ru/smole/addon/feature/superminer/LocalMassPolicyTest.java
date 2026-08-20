package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LocalMassPolicyTest {

    @Test
    void an_empty_pool_has_no_cluster() {
        assertEquals(0, LocalMassPolicy.densestCluster(new float[0], new float[0], 60));
    }

    @Test
    void a_lone_block_is_a_cluster_of_one() {
        assertEquals(1, LocalMassPolicy.densestCluster(new float[]{0}, new float[]{0}, 60));
    }

    @Test
    void blocks_inside_the_cone_of_each_other_count_together() {
        float[] yaw = {0, 10, 20, 30};
        float[] pitch = {0, 0, 0, 0};
        assertEquals(4, LocalMassPolicy.densestCluster(yaw, pitch, 60));
    }

    @Test
    void a_scatter_all_around_the_body_is_not_a_mass() {
        // The measured case: eight candidates spread over the whole sphere read as "local mass
        // worth sweeping" under a plain count, and the head then swung 50-150 degrees for each
        // one — 265 degrees of travel PER BLOCK in the worst window.
        float[] yaw = {0, 90, 180, 270};
        float[] pitch = {0, 0, 0, 0};
        assertEquals(1, LocalMassPolicy.densestCluster(yaw, pitch, 60));
    }

    @Test
    void the_densest_cluster_wins_not_the_first_one() {
        float[] yaw = {0, 180, 185, 190};
        float[] pitch = {0, 0, 0, 0};
        assertEquals(3, LocalMassPolicy.densestCluster(yaw, pitch, 60));
    }

    @Test
    void pitch_counts_the_same_as_yaw() {
        float[] yaw = {0, 0};
        float[] pitch = {0, 80};
        assertEquals(1, LocalMassPolicy.densestCluster(yaw, pitch, 60));
        assertEquals(2, LocalMassPolicy.densestCluster(yaw, pitch, 90));
    }

    @Test
    void yaw_wraps_so_the_seam_is_not_a_gap() {
        float[] yaw = {350, 10};
        float[] pitch = {0, 0};
        assertEquals(2, LocalMassPolicy.densestCluster(yaw, pitch, 60));
    }

    @Test
    void a_cone_of_zero_or_less_is_off_and_answers_the_whole_pool() {
        float[] yaw = {0, 90, 180, 270};
        float[] pitch = {0, 0, 0, 0};
        assertEquals(4, LocalMassPolicy.densestCluster(yaw, pitch, 0));
        assertEquals(4, LocalMassPolicy.densestCluster(yaw, pitch, -1));
    }
}
