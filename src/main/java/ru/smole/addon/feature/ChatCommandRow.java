package ru.smole.addon.feature;

/**
 * One chat trigger: a regex to look for in a received message, the command to send back,
 * how long to wait before sending it, and how long the rule stays quiet afterwards.
 */
public record ChatCommandRow(String regex, String command, int delay, int cooldown, boolean hide) {}
