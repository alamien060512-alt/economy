package dev.smpcore.util;

import dev.smpcore.database.TradeException;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;

import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Brings asynchronous results back to the main thread. Continuations are queued, so those still
 * pending at shutdown can be run by {@link #drain()} and no paid-for item gets lost.
 */
public final class Tasks {

    private final Plugin plugin;
    private final Queue<Runnable> pending = new ConcurrentLinkedQueue<>();

    public Tasks(Plugin plugin) {
        this.plugin = plugin;
    }

    public <T> void then(CompletableFuture<T> future, Consumer<T> success) {
        then(future, success, failure -> {
        });
    }

    public <T> void then(CompletableFuture<T> future, Consumer<T> success, Consumer<Throwable> failure) {
        future.whenComplete((value, error) -> {
            pending.add(() -> {
                if (error == null) {
                    success.accept(value);
                } else {
                    failure.accept(error instanceof CompletionException && error.getCause() != null
                            ? error.getCause() : error);
                }
            });
            schedule();
        });
    }

    private void schedule() {
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, this::drain);
        } catch (IllegalPluginAccessException exception) {
            // The plugin is disabling; onDisable drains the queue itself.
            plugin.getLogger().fine("Continuation left for shutdown: " + exception.getMessage());
        }
    }

    /** Runs every queued continuation. Main thread only. */
    public void drain() {
        Runnable next;
        while ((next = pending.poll()) != null) {
            try {
                next.run();
            } catch (RuntimeException exception) {
                plugin.getLogger().log(Level.SEVERE, "Error in a task continuation", exception);
            }
        }
    }

    /** The message to show a player for a failed operation. */
    public static String describe(Throwable failure) {
        return failure instanceof TradeException
                ? failure.getMessage()
                : "<red>Something went wrong. Please tell an administrator.";
    }
}
