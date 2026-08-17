package ru.smole.addon.feature.boss;

/**
 * A single line of hologram text together with the position of the entity carrying it.
 *
 * <p>{@code sourceId} is the entity id and {@code lineIndex} the 0-based index of the line inside
 * that entity's text: one {@code text_display} can hold both hologram lines separated by {@code \n},
 * while a pair of armor stands carries one line each. The scanner needs both to tell those apart.
 */
public record HologramLine(int sourceId, int lineIndex, String text, double x, double y, double z) {
}
