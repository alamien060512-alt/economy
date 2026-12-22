package dev.smpcore.social;

import dev.smpcore.database.DatabaseManager;
import dev.smpcore.setting.Setting;
import dev.smpcore.setting.SettingsService;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.entity.Player;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Follows, friendships (mutual follows) and ignore lists of online players. */
public final class SocialService {

    private record Relations(Set<UUID> following, Set<UUID> followers, Set<UUID> ignored, Set<UUID> autoAccept) {
    }

    private final Server server;
    private final DatabaseManager database;
    private final SettingsService settings;
    private final Map<UUID, Relations> cache = new ConcurrentHashMap<>();

    public SocialService(Server server, DatabaseManager database, SettingsService settings) {
        this.server = server;
        this.database = database;
        this.settings = settings;
    }

    public void load(UUID player) {
        String id = player.toString();
        database.transaction(connection -> new Relations(
                uuids(connection, "SELECT target_uuid FROM follows WHERE follower_uuid = ?", id),
                uuids(connection, "SELECT follower_uuid FROM follows WHERE target_uuid = ?", id),
                uuids(connection, "SELECT ignored_uuid FROM ignores WHERE blocker_uuid = ?", id),
                uuids(connection, "SELECT friend_uuid FROM friend_options WHERE owner_uuid = ? AND auto_accept_tpa = 1", id)),
                relations -> cache.put(player, relations));
    }

    public void unload(UUID player) {
        database.transaction(connection -> null, ignored -> cache.remove(player));
    }

    public boolean isFriend(UUID player, UUID other) {
        Relations relations = cache.get(player);
        return relations != null && relations.following().contains(other) && relations.followers().contains(other);
    }

    public Set<UUID> friends(UUID player) {
        Relations relations = cache.get(player);
        if (relations == null) {
            return Set.of();
        }
        Set<UUID> result = new HashSet<>(relations.following());
        result.retainAll(relations.followers());
        return result;
    }

    public boolean isIgnoring(UUID blocker, UUID other) {
        Relations relations = cache.get(blocker);
        return relations != null && relations.ignored().contains(other);
    }

    public Set<UUID> ignored(UUID player) {
        Relations relations = cache.get(player);
        return relations == null ? Set.of() : Set.copyOf(relations.ignored());
    }

    public Set<UUID> following(UUID player) {
        Relations relations = cache.get(player);
        return relations == null ? Set.of() : Set.copyOf(relations.following());
    }

    /** Whether {@code owner} accepts this friend's teleport requests without asking. */
    public boolean autoAccepts(UUID owner, UUID friend) {
        Relations relations = cache.get(owner);
        return relations != null && relations.autoAccept().contains(friend) && isFriend(owner, friend);
    }

    public void setAutoAccept(UUID owner, UUID friend, boolean accept) {
        Relations own = cache.get(owner);
        if (own != null) {
            toggle(own.autoAccept(), friend, accept);
        }
        database.update("""
                INSERT INTO friend_options (owner_uuid, friend_uuid, auto_accept_tpa) VALUES (?, ?, ?)
                ON CONFLICT(owner_uuid, friend_uuid) DO UPDATE SET auto_accept_tpa = excluded.auto_accept_tpa""",
                owner.toString(), friend.toString(), accept ? 1 : 0);
    }

    public void setFollowing(UUID follower, UUID target, boolean following) {
        Relations own = cache.get(follower);
        if (own != null) {
            toggle(own.following(), target, following);
        }
        Relations theirs = cache.get(target);
        if (theirs != null) {
            toggle(theirs.followers(), follower, following);
        }
        database.update(following
                        ? "INSERT OR IGNORE INTO follows (follower_uuid, target_uuid) VALUES (?, ?)"
                        : "DELETE FROM follows WHERE follower_uuid = ? AND target_uuid = ?",
                follower.toString(), target.toString());
    }

    public void setIgnoring(UUID blocker, UUID target, boolean ignoring) {
        Relations own = cache.get(blocker);
        if (own != null) {
            toggle(own.ignored(), target, ignoring);
        }
        database.update(ignoring
                        ? "INSERT OR IGNORE INTO ignores (blocker_uuid, ignored_uuid) VALUES (?, ?)"
                        : "DELETE FROM ignores WHERE blocker_uuid = ? AND ignored_uuid = ?",
                blocker.toString(), target.toString());
    }

    /** Tells online friends about a purchase, unless the buyer keeps transactions private. */
    public void announcePurchase(Player buyer, Component message) {
        if (settings.enabled(buyer.getUniqueId(), Setting.PRIVATE_TRANSACTIONS)) {
            return;
        }
        for (UUID friend : friends(buyer.getUniqueId())) {
            Player online = server.getPlayer(friend);
            if (online != null && !isIgnoring(friend, buyer.getUniqueId())) {
                online.sendMessage(message);
            }
        }
    }

    /** Whether {@code first} and {@code second} follow each other, read inside a transaction. */
    public static boolean storedFriends(Connection connection, UUID first, UUID second) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                SELECT COUNT(*) FROM follows WHERE follower_uuid = ? AND target_uuid = ?
                   OR follower_uuid = ? AND target_uuid = ?""",
                first.toString(), second.toString(), second.toString(), first.toString());
             ResultSet result = statement.executeQuery()) {
            return result.next() && result.getInt(1) == 2;
        }
    }

    /** Whether {@code blocker} ignores {@code other}, read inside a transaction. */
    public static boolean storedIgnore(Connection connection, UUID blocker, UUID other) throws SQLException {
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT 1 FROM ignores WHERE blocker_uuid = ? AND ignored_uuid = ?",
                blocker.toString(), other.toString());
             ResultSet result = statement.executeQuery()) {
            return result.next();
        }
    }

    private static void toggle(Set<UUID> set, UUID value, boolean present) {
        if (present) {
            set.add(value);
        } else {
            set.remove(value);
        }
    }

    private static Set<UUID> uuids(Connection connection, String sql, String parameter) throws SQLException {
        Set<UUID> result = ConcurrentHashMap.newKeySet();
        try (PreparedStatement statement = DatabaseManager.prepare(connection, sql, parameter);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                result.add(UUID.fromString(rows.getString(1)));
            }
        }
        return result;
    }
}
