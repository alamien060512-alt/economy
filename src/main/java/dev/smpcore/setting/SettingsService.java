package dev.smpcore.setting;

import dev.smpcore.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Cached preferences of online players. Reads are safe from any thread. */
public final class SettingsService {

    private final DatabaseManager database;
    private final Map<UUID, Map<String, String>> cache = new ConcurrentHashMap<>();

    public SettingsService(DatabaseManager database) {
        this.database = database;
    }

    public void load(UUID player) {
        database.transaction(connection -> {
            Map<String, String> values = new HashMap<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT setting_key, value FROM player_settings WHERE uuid = ?", player.toString());
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    values.put(result.getString(1), result.getString(2));
                }
            }
            return values;
        }, values -> cache.put(player, new ConcurrentHashMap<>(values)));
    }

    public void unload(UUID player) {
        // Queued behind any load still in flight, so it cannot re-add the entry afterwards.
        database.transaction(connection -> null, ignored -> cache.remove(player));
    }

    public String value(UUID player, Setting setting) {
        Map<String, String> values = cache.get(player);
        return values == null ? setting.defaultValue() : values.getOrDefault(setting.key(), setting.defaultValue());
    }

    public boolean enabled(UUID player, Setting setting) {
        return Boolean.parseBoolean(value(player, setting));
    }

    public PrivacyTier tier(UUID player, Setting setting) {
        return parseTier(value(player, setting), setting);
    }

    public void set(UUID player, Setting setting, String value) {
        Map<String, String> values = cache.get(player);
        if (values != null) {
            values.put(setting.key(), value);
        }
        database.update("""
                INSERT INTO player_settings (uuid, setting_key, value) VALUES (?, ?, ?)
                ON CONFLICT(uuid, setting_key) DO UPDATE SET value = excluded.value""",
                player.toString(), setting.key(), value);
    }

    /** Reads a privacy tier straight from the database, for offline players inside a transaction. */
    public static PrivacyTier storedTier(Connection connection, UUID player, Setting setting) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT value FROM player_settings WHERE uuid = ? AND setting_key = ?",
                player.toString(), setting.key());
             ResultSet result = statement.executeQuery()) {
            return parseTier(result.next() ? result.getString(1) : setting.defaultValue(), setting);
        }
    }

    private static PrivacyTier parseTier(String value, Setting setting) {
        for (PrivacyTier tier : PrivacyTier.values()) {
            if (tier.name().equalsIgnoreCase(value)) {
                return tier;
            }
        }
        return PrivacyTier.valueOf(setting.defaultValue());
    }
}
