package dev.smpcore;

/**
 * A self-contained feature set (economy, spawners, teams and so on).
 * Modules are enabled after the database is ready and disabled, in reverse order, before it closes.
 */
public interface Module {

    /** Registers commands, listeners and tasks. */
    void enable();

    /** Flushes any unsaved state. Database writes queued here are completed before shutdown. */
    default void disable() {
    }
}
