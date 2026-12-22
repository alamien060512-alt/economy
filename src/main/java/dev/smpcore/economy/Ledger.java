package dev.smpcore.economy;

import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Balance changes inside one transaction. Obtained through {@link EconomyService#execute}; if anything
 * throws, none of the changes happen.
 */
public final class Ledger {

    private final Connection connection;
    private final long maxCents;
    private final Set<UUID> touched = new HashSet<>();

    Ledger(Connection connection, long maxCents) {
        this.connection = connection;
        this.maxCents = maxCents;
    }

    /** For the caller's own statements within the same transaction. */
    public Connection connection() {
        return connection;
    }

    Set<UUID> touched() {
        return touched;
    }

    /** Marks a balance to be refreshed in the cache after commit. */
    public void touch(UUID player) {
        touched.add(player);
    }

    public long money(UUID player) throws SQLException {
        return read("SELECT money_cents FROM balances WHERE uuid = ?", player);
    }

    public long shards(UUID player) throws SQLException {
        return read("SELECT shards FROM balances WHERE uuid = ?", player);
    }

    /** Takes money the player is spending. */
    public void withdraw(UUID player, long cents) throws SQLException {
        take(player, "money_cents", cents, "<red>You do not have enough money.");
        stat(player, Stat.MONEY_SPENT, cents);
    }

    /** Adds money the player earned, up to the configured maximum balance. */
    public void deposit(UUID player, long cents) throws SQLException {
        give(player, cents);
        stat(player, Stat.MONEY_EARNED, cents);
    }

    /** Returns money the player had set aside, without counting it as earnings. */
    public void refund(UUID player, long cents) throws SQLException {
        give(player, cents);
        stat(player, Stat.MONEY_SPENT, -cents);
    }

    public void setMoney(UUID player, long cents) throws SQLException {
        ensure(player);
        DatabaseManager.execute(connection, "UPDATE balances SET money_cents = ? WHERE uuid = ?",
                Math.clamp(cents, 0, maxCents), player.toString());
        touched.add(player);
    }

    public void takeShards(UUID player, long amount) throws SQLException {
        take(player, "shards", amount, "<red>You do not have enough shards.");
    }

    public void giveShards(UUID player, long amount) throws SQLException {
        ensure(player);
        DatabaseManager.execute(connection, "UPDATE balances SET shards = shards + ? WHERE uuid = ?",
                Math.max(0, amount), player.toString());
        touched.add(player);
    }

    public void setShards(UUID player, long amount) throws SQLException {
        ensure(player);
        DatabaseManager.execute(connection, "UPDATE balances SET shards = ? WHERE uuid = ?",
                Math.max(0, amount), player.toString());
        touched.add(player);
    }

    public void stat(UUID player, Stat stat, long delta) throws SQLException {
        DatabaseManager.execute(connection, "INSERT OR IGNORE INTO stats (uuid) VALUES (?)", player.toString());
        // The column name comes from the enum, never from input.
        DatabaseManager.execute(connection, "UPDATE stats SET " + stat.column() + " = MAX(0, "
                + stat.column() + " + ?) WHERE uuid = ?", delta, player.toString());
    }

    private void give(UUID player, long cents) throws SQLException {
        if (cents < 0) {
            throw new TradeException("<red>Invalid amount.");
        }
        ensure(player);
        DatabaseManager.execute(connection,
                "UPDATE balances SET money_cents = MIN(?, money_cents + ?) WHERE uuid = ?",
                maxCents, cents, player.toString());
        touched.add(player);
    }

    private void take(UUID player, String column, long amount, String message) throws SQLException {
        if (amount < 0) {
            throw new TradeException("<red>Invalid amount.");
        }
        ensure(player);
        int changed = DatabaseManager.execute(connection, "UPDATE balances SET " + column + " = " + column
                + " - ? WHERE uuid = ? AND " + column + " >= ?", amount, player.toString(), amount);
        if (changed != 1) {
            throw new TradeException(message);
        }
        touched.add(player);
    }

    private void ensure(UUID player) throws SQLException {
        DatabaseManager.execute(connection, "INSERT OR IGNORE INTO balances (uuid) VALUES (?)", player.toString());
    }

    private long read(String sql, UUID player) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(connection, sql, player.toString());
             ResultSet result = statement.executeQuery()) {
            return result.next() ? result.getLong(1) : 0;
        }
    }
}
