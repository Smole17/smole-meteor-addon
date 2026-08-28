package ru.smole.addon.feature.superminer;

public final class AscentRoutePolicy {

    private AscentRoutePolicy() {}

    public enum RouteOutcome {
        COOLED,
        UNCARVABLE,
        VIABLE
    }

    public static int bestRoute(RouteOutcome[] outcomes, int[] remaining) {
        int best = -1;
        for (int i = 0; i < outcomes.length; i++) {
            if (outcomes[i] != RouteOutcome.VIABLE) continue;
            if (best == -1 || remaining[i] < remaining[best]) best = i;
        }
        return best;
    }

    public static String routeRefusal(RouteOutcome[] outcomes) {
        for (RouteOutcome o : outcomes) {
            if (o != RouteOutcome.COOLED) return null;
        }
        return AscentStepPolicy.COOL;
    }
}
