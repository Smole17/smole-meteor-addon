package ru.smole.addon.feature.farm;

/**
 * Balance and income per second off the boss bar panel. Either field may be null when the panel
 * was drawn only in part.
 *
 * <p>Never written to disk: money moves every second, and a balance restored from a file would be
 * wrong the moment it was read.
 */
public record AccountReading(Double balance, Double incomePerSecond, long seenAt) {
}
