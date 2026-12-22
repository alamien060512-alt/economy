package dev.smpcore.economy;

import dev.smpcore.database.DatabaseManager;
import dev.smpcore.placeholder.LiveStat;
import dev.smpcore.placeholder.PlaceholderService;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The internal money and shard economy. SQLite is the source of truth; every change is a serialised
 * transaction, and balances of online players are cached from its committed result.
 */
public final class EconomyService {

    public record Balance(long moneyCents, long shards) {
    }

    @FunctionalInterface
    public interface LedgerFunction<T> {
        T apply(Ledger ledger) throws SQLException;
    }

    private record Outcome<T>(T value, Map<UUID, Balance> balances) {
    }

    private final DatabaseManager database;
    private final long maxCents;
    private final Map<UUID, Balance> cache = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> tracked = new ConcurrentHashMap<>();

    public EconomyService(DatabaseManager database, PlaceholderService placeholders, long maxCents) {
        this.database = database;
        this.maxCents = maxCents;
        placeholders.setLiveSource(LiveStat.MONEY_CENTS, id -> {
            Balance balance = cache.get(id);
            return balance == null ? OptionalLong.empty() : OptionalLong.of(balance.moneyCents());
        });
        placeholders.setLiveSource(LiveStat.SHARDS, id -> {
            Balance balance = cache.get(id);
            return balance == null ? OptionalLong.empty() : OptionalLong.of(balance.shards());
        });
    }

    /** Runs balance changes atomically. */
    public <T> CompletableFuture<T> execute(LedgerFunction<T> function) {
        return database.transaction(connection -> {
            Ledger ledger = new Ledger(connection, maxCents);
            T value = function.apply(ledger);
            Map<UUID, Balance> balances = new HashMap<>();
            for (UUID player : ledger.touched()) {
                if (tracked.containsKey(player)) {
                    balances.put(player, new Balance(ledger.money(player), ledger.shards(player)));
                }
            }
            return new Outcome<>(value, balances);
        }, outcome -> cache.putAll(outcome.balances())).thenApply(Outcome::value);
    }

    public void load(UUID player) {
        tracked.put(player, true);
        execute(ledger -> {
            ledger.touch(player);
            return null;
        });
    }

    public void unload(UUID player) {
        database.transaction(connection -> null, ignored -> {
            tracked.remove(player);
            cache.remove(player);
        });
    }

    /** The cached balance of an online player, or zero while it is still loading. */
    public Balance cached(UUID player) {
        return cache.getOrDefault(player, new Balance(0, 0));
    }

    /** The current balance of any player, online or not. */
    public CompletableFuture<Balance> balance(UUID player) {
        return execute(ledger -> new Balance(ledger.money(player), ledger.shards(player)));
    }

    public long maxCents() {
        return maxCents;
    }
}
