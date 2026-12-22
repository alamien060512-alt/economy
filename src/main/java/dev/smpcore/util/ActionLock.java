package dev.smpcore.util;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Allows each player one in-flight market action at a time, so spam clicking cannot queue duplicates.
 * Correctness does not depend on it: every trade is re-validated inside its transaction.
 */
public final class ActionLock {

    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();

    public boolean acquire(UUID player) {
        return busy.add(player);
    }

    public void release(UUID player) {
        busy.remove(player);
    }
}
