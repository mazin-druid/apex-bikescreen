package dev.bikescreen;

// The projection helper, running in Shizuku's shell-privileged process.
interface IHelper {
    // Shizuku calls this transaction to stop the helper
    void destroy() = 16777114;

    // Start (or keep) the projection server; only clients presenting `token` are accepted.
    String start(String token) = 1;

    // Phone screen on/off while riding; stays as set across video sessions.
    void screen(boolean on) = 2;
}
