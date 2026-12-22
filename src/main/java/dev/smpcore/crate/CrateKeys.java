package dev.smpcore.crate;

import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Virtual crate keys. All methods run inside a caller's transaction. */
public final class CrateKeys {

    private CrateKeys() {
    }

    public static void add(Connection connection, UUID player, String crate, long amount) throws SQLException {
        DatabaseManager.execute(connection, """
                INSERT INTO crate_keys (uuid, crate, amount) VALUES (?, ?, ?)
                ON CONFLICT(uuid, crate) DO UPDATE SET amount = amount + excluded.amount""",
                player.toString(), crate, amount);
    }

    /** Removes exactly {@code amount} keys or fails. */
    static void take(Connection connection, UUID player, String crate, long amount) throws SQLException {
        int changed = DatabaseManager.execute(connection,
                "UPDATE crate_keys SET amount = amount - ? WHERE uuid = ? AND crate = ? AND amount >= ?",
                amount, player.toString(), crate, amount);
        if (changed != 1) {
            throw new TradeException("<red>Not enough keys.");
        }
    }

    static Map<String, Long> all(Connection connection, UUID player) throws SQLException {
        Map<String, Long> keys = new HashMap<>();
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT crate, amount FROM crate_keys WHERE uuid = ?", player.toString());
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                keys.put(result.getString(1), result.getLong(2));
            }
        }
        return keys;
    }
}
