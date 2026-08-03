package ru.smole.addon.desktop;

import java.util.List;
import java.util.Locale;

/**
 * Turns a failsafe report into an argv array for the platform's own notification
 * command. Pure and stateless — every judgement about <em>whether</em> to notify
 * lives in {@link DesktopNotifier}.
 *
 * <p>An external process rather than {@code java.awt.SystemTray}: Minecraft runs on
 * macOS under {@code -XstartOnFirstThread}, which hands the process's first thread to
 * GLFW, and AWT wants that same thread for its own event loop. Initialising AWT from a
 * mod under that flag risks hanging the client. The CLI route also gets the sound for
 * free, which {@code SystemTray} has no way to produce.
 */
public final class DesktopCommand {

    public enum Os { MAC, WINDOWS, LINUX, UNKNOWN }

    /** Long enough for any failsafe line, short enough that nothing can flood a toast. */
    private static final int MAX_BODY = 200;

    /** Everything a failsafe body legitimately contains, and nothing that can close a
     *  string literal in either AppleScript or PowerShell. */
    private static final String PUNCTUATION = " -_.,:()+—";

    private DesktopCommand() {
    }

    public static Os detect(String osName) {
        if (osName == null) return Os.UNKNOWN;
        String name = osName.toLowerCase(Locale.ROOT);
        if (name.startsWith("mac")) return Os.MAC;
        if (name.startsWith("windows")) return Os.WINDOWS;
        if (name.contains("linux")) return Os.LINUX;
        return Os.UNKNOWN;
    }

    /**
     * Whitelist filter. The body is built from closed enums today, so nothing hostile
     * can reach it — this belongs to the boundary, not to the current caller.
     */
    public static String sanitize(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < MAX_BODY; i++) {
            char c = raw.charAt(i);
            if (allowed(c)) out.append(c);
        }
        return out.toString();
    }

    private static boolean allowed(char c) {
        if (c >= 'a' && c <= 'z') return true;
        if (c >= 'A' && c <= 'Z') return true;
        if (c >= '0' && c <= '9') return true;
        return PUNCTUATION.indexOf(c) >= 0;
    }

    /** Empty when the platform has no command we know — the caller launches nothing. */
    public static List<String> argv(Os os, String title, String body) {
        String t = sanitize(title);
        String b = sanitize(body);
        return switch (os) {
            case MAC -> List.of("osascript", "-e",
                "display notification \"" + b + "\""
                    + " with title \"" + t + "\""
                    + " sound name \"Sosumi\"");
            case WINDOWS -> List.of("powershell", "-NoProfile", "-NonInteractive",
                "-WindowStyle", "Hidden", "-Command", powershell(t, b));
            case LINUX -> List.of("notify-send", "-u", "critical", t, b);
            case UNKNOWN -> List.of();
        };
    }

    /**
     * A {@code NotifyIcon} balloon rather than a WinRT toast: Windows 10 and 11 render
     * the balloon as a normal toast by themselves, and it needs no registered AppID,
     * which the WinRT path does. Execution policy governs script <em>files</em>, not
     * {@code -Command}, so this runs on a stock machine.
     */
    private static String powershell(String title, String body) {
        return "Add-Type -AssemblyName System.Windows.Forms,System.Drawing; "
            + "[System.Media.SystemSounds]::Exclamation.Play(); "
            + "$n=New-Object System.Windows.Forms.NotifyIcon; "
            + "$n.Icon=[System.Drawing.SystemIcons]::Warning; "
            + "$n.Visible=$true; "
            + "$n.ShowBalloonTip(10000,'" + title + "','" + body + "',"
            + "[System.Windows.Forms.ToolTipIcon]::Warning); "
            + "Start-Sleep -Seconds 6; "
            + "$n.Dispose()";
    }
}
