package dev.smpcore.moderation;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.util.Messages;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Suspicion scores (0-100), the flag log and the frozen list. */
public final class SusService {

    private static final long REPEAT_MILLIS = 5_000;

    private final SMPCorePlugin plugin;
    private final Set<UUID> frozen = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> recent = new HashMap<>();

    public SusService(SMPCorePlugin plugin) {
        this.plugin = plugin;
        plugin.database().transaction(connection -> {
            Set<UUID> ids = new HashSet<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT uuid FROM sus_scores WHERE frozen = 1");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    ids.add(UUID.fromString(result.getString(1)));
                }
            }
            frozen.addAll(ids);
            return null;
        }).join();
    }

    public boolean isFrozen(UUID player) {
        return frozen.contains(player);
    }

    public void setFrozen(UUID player, boolean value) {
        if (value) {
            frozen.add(player);
        } else {
            frozen.remove(player);
        }
        plugin.database().update("""
                INSERT INTO sus_scores (uuid, score, frozen) VALUES (?, 0, ?)
                ON CONFLICT(uuid) DO UPDATE SET frozen = excluded.frozen""", player.toString(), value ? 1 : 0);
    }

    public void addScore(UUID player, int amount) {
        plugin.database().update("""
                INSERT INTO sus_scores (uuid, score) VALUES (?, MAX(0, MIN(100, ?)))
                ON CONFLICT(uuid) DO UPDATE SET score = MAX(0, MIN(100, score + ?))""",
                player.toString(), amount, amount);
    }

    /**
     * Records a detection, raises the score and alerts staff. The same check on the same player is
     * only counted once every few seconds. Main thread only.
     */
    public void flag(Player player, String source, String check, String details, int weight) {
        long now = System.currentTimeMillis();
        String key = player.getUniqueId() + ":" + source + ":" + check;
        if (recent.getOrDefault(key, 0L) > now) {
            return;
        }
        recent.put(key, now + REPEAT_MILLIS);
        if (recent.size() > 2_000) {
            recent.values().removeIf(until -> until < now);
        }
        String clipped = details.length() > 200 ? details.substring(0, 200) : details;
        plugin.database().update("""
                INSERT INTO sus_logs (target_uuid, source, check_name, details, weight, created_at)
                VALUES (?, ?, ?, ?, ?, ?)""",
                player.getUniqueId().toString(), source, check, clipped, weight, now);
        addScore(player.getUniqueId(), weight);
        alert(player.getName(), "<gray>failed <yellow><check></yellow> <dark_gray>(" + "<source>) <gray><details>",
                Messages.value("check", check), Messages.value("source", source),
                Messages.value("details", clipped));
    }

    /** Sends staff a line about a player with inspect and teleport buttons. */
    public void alert(String target, String message,
                      net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers) {
        // Player names are restricted to word characters; anything else gets no clickable buttons.
        String buttons = target.matches("[.*]?[A-Za-z0-9_]{1,16}")
                ? " <click:run_command:'/sus " + target + "'><aqua>[Inspect]</aqua></click>"
                + " <click:run_command:'/sus tp " + target + "'><light_purple>[Teleport]</light_purple></click>"
                : "";
        var all = new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[resolvers.length + 1];
        System.arraycopy(resolvers, 0, all, 0, resolvers.length);
        all[resolvers.length] = Messages.value("target", target);
        for (Player staff : plugin.getServer().getOnlinePlayers()) {
            if (staff.hasPermission("core.sus.staff")) {
                Messages.send(staff, "<red><bold>SUS</bold> <white><target></white> " + message + buttons, all);
            }
        }
        Messages.send(plugin.getServer().getConsoleSender(), "SUS <target> " + message, all);
    }
}
