package ru.smole.addon.util;

import lombok.experimental.UtilityClass;

@UtilityClass
public class TextUtil {

    // Digits are spelled out instead of \d: this literal used to read "\\\\d", which reaches
    // the regex engine as an escaped backslash and matched a literal \ — so §0-§9 survived
    // text that had supposedly been uncolored.
    private final String COLOR_PATTERN = "(?i)§[0-9A-FK-ORX]";

    public String uncolored(String text) {
        return text.replaceAll(COLOR_PATTERN, "");
    }
}
