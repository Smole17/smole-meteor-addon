package ru.smole.addon.util;

import lombok.experimental.UtilityClass;

@UtilityClass
public class TextUtil {

    private final String COLOR_PATTERN = "(?i)§[\\\\dA-FK-ORX]";

    public String uncolored(String text) {
        return text.replaceAll(COLOR_PATTERN, "");
    }
}
