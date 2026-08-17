package ru.smole.addon.feature.boss;

/** One boss name paired with the countdown read off its hologram, in seconds. */
public record BossReading(String boss, long remainingSeconds) {
}
