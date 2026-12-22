package dev.smpcore.player;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.placeholder.PlaceholderService;
import dev.smpcore.util.Formats;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Creates each player's database rows on join and resolves names of offline players.
 * IP addresses are only stored as salted hashes, used to detect bounty farming between alts.
 */
public final class PlayerDirectory implements Listener {

    public record KnownPlayer(UUID uuid, String name) {
    }

    private final SMPCorePlugin plugin;
    private final DatabaseManager database;
    private final PlaceholderService placeholders;
    private final Map<UUID, CompletableFuture<Void>> ready = new ConcurrentHashMap<>();
    private final List<Consumer<Player>> readyListeners = new ArrayList<>();
    private CompletableFuture<String> salt;

    public PlayerDirectory(SMPCorePlugin plugin, DatabaseManager database, PlaceholderService placeholders) {
        this.plugin = plugin;
        this.database = database;
        this.placeholders = placeholders;
    }

    public void start() {
        salt = database.transaction(connection -> {
            DatabaseManager.execute(connection, "INSERT OR IGNORE INTO meta (key, value) VALUES ('ip_salt', ?)",
                    UUID.randomUUID().toString());
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT value FROM meta WHERE key = 'ip_salt'");
                 ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("IP salt is missing");
                }
                return result.getString(1);
            }
        });
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** Registers players who were already online when the plugin enabled. Call after all modules. */
    public void registerOnlinePlayers() {
        plugin.getServer().getOnlinePlayers().forEach(this::register);
    }

    /** Runs on the main thread for each joining player, once their database rows exist. */
    public void onReady(Consumer<Player> listener) {
        readyListeners.add(listener);
    }

    /** Completes once the online player's rows exist. */
    public CompletableFuture<Void> whenReady(UUID player) {
        return ready.getOrDefault(player, CompletableFuture.completedFuture(null));
    }

    /** Case-insensitive lookup of any player who has joined before. */
    public CompletableFuture<Optional<KnownPlayer>> findByName(String name) {
        return database.query(connection -> {
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT uuid, name FROM players WHERE name_lower = ? ORDER BY last_seen DESC LIMIT 1",
                    name.toLowerCase(Locale.ROOT));
                 ResultSet result = statement.executeQuery()) {
                return result.next()
                        ? Optional.of(new KnownPlayer(UUID.fromString(result.getString(1)), result.getString(2)))
                        : Optional.<KnownPlayer>empty();
            }
        });
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        register(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        ready.remove(id);
        placeholders.markOffline(id);
        database.update("UPDATE players SET last_seen = ? WHERE uuid = ?",
                System.currentTimeMillis(), id.toString());
    }

    private void register(Player player) {
        UUID id = player.getUniqueId();
        String name = player.getName();
        InetSocketAddress address = player.getAddress();
        String ip = address == null || address.getAddress() == null ? null : address.getAddress().getHostAddress();
        long startingMoney = Formats.toCents(plugin.configs().main().getDouble("economy.starting-balance", 0));
        long startingShards = plugin.configs().main().getLong("economy.starting-shards", 0);

        CompletableFuture<Void> future = salt.thenCompose(value -> database.transaction(connection -> {
            long now = System.currentTimeMillis();
            DatabaseManager.execute(connection, """
                    INSERT INTO players (uuid, name, name_lower, ip_hash, first_seen, last_seen)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, name_lower = excluded.name_lower,
                        ip_hash = excluded.ip_hash, last_seen = excluded.last_seen""",
                    id.toString(), name, name.toLowerCase(Locale.ROOT), ip == null ? null : hash(value, ip), now, now);
            DatabaseManager.execute(connection,
                    "INSERT OR IGNORE INTO balances (uuid, money_cents, shards) VALUES (?, ?, ?)",
                    id.toString(), Math.max(0, startingMoney), Math.max(0, startingShards));
            DatabaseManager.execute(connection, "INSERT OR IGNORE INTO stats (uuid) VALUES (?)", id.toString());
            return null;
        }));
        ready.put(id, future);
        plugin.tasks().then(future, ignored -> {
            if (plugin.isEnabled() && player.isOnline() && ready.get(id) == future) {
                placeholders.markOnline(id);
                readyListeners.forEach(listener -> listener.accept(player));
            }
        });
    }

    private static String hash(String salt, String ip) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((salt + ip).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
