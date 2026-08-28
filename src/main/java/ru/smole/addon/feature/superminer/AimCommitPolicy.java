package ru.smole.addon.feature.superminer;

import java.util.List;

public final class AimCommitPolicy {

    private AimCommitPolicy() {}

    public static final int ONE_SHOT_TICKS = 1;

    public static boolean crossable(int breakTicks) {
        return breakTicks <= ONE_SHOT_TICKS;
    }

    public static boolean commits(double halfExtent, int breakTicks) {
        return SubCubeAimPolicy.subCube(halfExtent) || !crossable(breakTicks);
    }

    public static boolean anyCrossable(List<SweepAimController.Candidate> pool) {
        for (SweepAimController.Candidate c : pool) {
            if (crossable(c.breakTicks())) return true;
        }
        return false;
    }
}
