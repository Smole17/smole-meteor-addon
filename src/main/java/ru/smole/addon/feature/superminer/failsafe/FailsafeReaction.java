package ru.smole.addon.feature.superminer.failsafe;

/** What to do once a failsafe commits. */
public enum FailsafeReaction {

    /** Release every key, hand the camera back, and stay quiet for the hold window.
     *  If nothing else happens the miner resumes on its own. The graduated response:
     *  a benign event (a warp pad, someone walking past) costs a pause, not a session. */
    Pause,

    /** Toggle the module off. Safest, and the right choice when nobody is watching
     *  the client — but an AFK grind ends here. */
    Disable,

    /** Report only: chat line, Discord notification, and — with
     *  {@code failsafe-desktop-alert} on — a native OS notification with a sound.
     *  Mining continues. For tuning the thresholds against a live server before
     *  trusting the reaction. */
    AlertOnly
}
