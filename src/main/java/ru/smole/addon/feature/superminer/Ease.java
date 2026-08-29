package ru.smole.addon.feature.superminer;

import java.util.Random;
import java.util.function.DoubleUnaryOperator;

public enum Ease {
    EASE_OUT_SINE(x -> Math.sin((x * Math.PI) / 2.0)),
    EASE_OUT_QUAD(x -> 1.0 - (1.0 - x) * (1.0 - x)),
    EASE_OUT_CUBIC(x -> 1.0 - Math.pow(1.0 - x, 3)),
    EASE_IN_OUT_SINE(x -> -(Math.cos(Math.PI * x) - 1.0) / 2.0),
    EASE_OUT_CIRC(x -> Math.sqrt(1.0 - (x - 1.0) * (x - 1.0)));

    private final DoubleUnaryOperator fn;

    Ease(DoubleUnaryOperator fn) {
        this.fn = fn;
    }

    public float invoke(float x) {
        return (float) fn.applyAsDouble(x);
    }

    public static Ease pick(Random random) {
        Ease[] all = values();
        return all[random.nextInt(all.length)];
    }
}
