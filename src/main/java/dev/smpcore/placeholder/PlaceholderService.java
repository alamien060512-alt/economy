package dev.smpcore.placeholder;

import dev.smpcore.database.DatabaseManager;
import dev.smpcore.util.Formats;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Answers {@code %core_...%} lookups from memory. It never blocks: unknown players return empty
 * values while their data loads in the background. Safe to call from any thread.
 */
public final class PlaceholderService {

    private static final int LEADERBOARD_SIZE = 100;
    private static final Pattern BALTOP = Pattern.compile("baltop_(\\d{1,3})_(name|balance|balance_short)");
    private static final Pattern PLAYTIME_TOP = Pattern.compile("playtimetop_(\\d{1,3})_(name|time)");
    private static final String CRATE_KEYS = "crate_keys_";
    private static final String NONE = "---";

    private record Entry(String name, long value) {
    }

    private final Plugin plugin;
    private final DatabaseManager database;
    private final Map<UUID, PlayerSnapshot> snapshots = new ConcurrentHashMap<>();
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final Set<UUID> loading = ConcurrentHashMap.newKeySet();
    private final Map<LiveStat, Function<UUID, OptionalLong>> liveSources = new ConcurrentHashMap<>();

    private volatile List<Entry> balanceTop = List.of();
    private volatile List<Entry> playtimeTop = List.of();
    private BukkitTask refreshTask;

    public PlaceholderService(Plugin plugin, DatabaseManager database) {
        this.plugin = plugin;
        this.database = database;
    }

    public void start(int refreshSeconds) {
        long period = Math.max(5, refreshSeconds) * 20L;
        refreshTask = plugin.getServer().getScheduler()
                .runTaskTimerAsynchronously(plugin, this::refresh, 1L, period);
    }

    public void stop() {
        if (refreshTask != null) {
            refreshTask.cancel();
            refreshTask = null;
        }
        snapshots.clear();
        online.clear();
        loading.clear();
        liveSources.clear();
    }

    /** The source must be thread-safe and return empty when it has no value for the player. */
    public void setLiveSource(LiveStat stat, Function<UUID, OptionalLong> source) {
        liveSources.put(stat, source);
    }

    public void markOnline(UUID player) {
        online.add(player);
        reload(player);
    }

    public void markOffline(UUID player) {
        online.remove(player);
    }

    /** Re-reads one player, for use right after a change that should show immediately. */
    public void reload(UUID player) {
        if (!loading.add(player)) {
            return;
        }
        database.query(connection -> load(connection, player)).whenComplete((snapshot, failure) -> {
            if (snapshot != null) {
                snapshots.put(player, snapshot);
            }
            loading.remove(player);
        });
    }

    private void refresh() {
        database.query(connection -> {
            balanceTop = loadTop(connection, """
                    SELECT p.name, b.money_cents FROM balances b JOIN players p ON p.uuid = b.uuid
                    ORDER BY b.money_cents DESC, p.name_lower LIMIT ?""");
            playtimeTop = loadTop(connection, """
                    SELECT p.name, s.playtime_seconds FROM stats s JOIN players p ON p.uuid = s.uuid
                    ORDER BY s.playtime_seconds DESC, p.name_lower LIMIT ?""");
            for (UUID player : online) {
                snapshots.put(player, load(connection, player));
            }
            snapshots.keySet().retainAll(online);
            return null;
        });
    }

    private static List<Entry> loadTop(Connection connection, String sql) throws SQLException {
        List<Entry> entries = new ArrayList<>(LEADERBOARD_SIZE);
        try (PreparedStatement statement = DatabaseManager.prepare(connection, sql, LEADERBOARD_SIZE);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                entries.add(new Entry(result.getString(1), result.getLong(2)));
            }
        }
        return List.copyOf(entries);
    }

    private static PlayerSnapshot load(Connection connection, UUID player) throws SQLException {
        String id = player.toString();
        long money = 0;
        long shards = 0;
        long balanceRank = 0;
        try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                SELECT b.money_cents, b.shards,
                       (SELECT COUNT(*) + 1 FROM balances o WHERE o.money_cents > b.money_cents)
                FROM balances b WHERE b.uuid = ?""", id);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                money = result.getLong(1);
                shards = result.getLong(2);
                balanceRank = result.getLong(3);
            }
        }

        long playtime = 0;
        long kills = 0;
        long deaths = 0;
        long playtimeRank = 0;
        try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                SELECT s.playtime_seconds, s.kills, s.deaths,
                       (SELECT COUNT(*) + 1 FROM stats o WHERE o.playtime_seconds > s.playtime_seconds)
                FROM stats s WHERE s.uuid = ?""", id);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                playtime = result.getLong(1);
                kills = result.getLong(2);
                deaths = result.getLong(3);
                playtimeRank = result.getLong(4);
            }
        }

        long bounty = 0;
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT total_cents FROM bounties WHERE target_uuid = ?", id);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                bounty = result.getLong(1);
            }
        }

        Set<UUID> friends = new HashSet<>();
        try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                SELECT a.target_uuid FROM follows a
                JOIN follows b ON b.follower_uuid = a.target_uuid AND b.target_uuid = a.follower_uuid
                WHERE a.follower_uuid = ?""", id);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                friends.add(UUID.fromString(result.getString(1)));
            }
        }

        String teamName = "";
        String teamTag = "";
        long teamBank = 0;
        try (PreparedStatement statement = DatabaseManager.prepare(connection, """
                SELECT t.name, t.tag, t.bank_cents FROM team_members m JOIN teams t ON t.id = m.team_id
                WHERE m.uuid = ?""", id);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                teamName = result.getString(1);
                teamTag = result.getString(2);
                teamBank = result.getLong(3);
            }
        }

        Map<String, Long> keys = new HashMap<>();
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT crate, amount FROM crate_keys WHERE uuid = ?", id);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                keys.put(result.getString(1).toLowerCase(Locale.ROOT), result.getLong(2));
            }
        }

        return new PlayerSnapshot(money, shards, playtime, kills, deaths, bounty, Set.copyOf(friends),
                teamName, teamTag, teamBank, Map.copyOf(keys), balanceRank, playtimeRank);
    }

    private PlayerSnapshot snapshot(UUID player) {
        PlayerSnapshot snapshot = snapshots.get(player);
        if (snapshot != null) {
            return snapshot;
        }
        reload(player);
        return PlayerSnapshot.EMPTY;
    }

    private long live(LiveStat stat, UUID player, long fallback) {
        Function<UUID, OptionalLong> source = liveSources.get(stat);
        return source == null ? fallback : source.apply(player).orElse(fallback);
    }

    /**
     * Resolves the part after {@code %core_}.
     *
     * @param player the viewing player, or null for server-wide placeholders
     * @return the value, or null if the placeholder does not exist
     */
    public String resolve(UUID player, String params) {
        String key = params.toLowerCase(Locale.ROOT);

        Matcher matcher = BALTOP.matcher(key);
        if (matcher.matches()) {
            Entry entry = entry(balanceTop, Integer.parseInt(matcher.group(1)));
            return switch (matcher.group(2)) {
                case "name" -> entry == null ? NONE : entry.name();
                case "balance" -> Formats.money(entry == null ? 0 : entry.value());
                default -> Formats.shortMoney(entry == null ? 0 : entry.value());
            };
        }
        matcher = PLAYTIME_TOP.matcher(key);
        if (matcher.matches()) {
            Entry entry = entry(playtimeTop, Integer.parseInt(matcher.group(1)));
            if (matcher.group(2).equals("name")) {
                return entry == null ? NONE : entry.name();
            }
            return Formats.duration(entry == null ? 0 : entry.value());
        }

        if (player == null) {
            return null;
        }
        PlayerSnapshot data = snapshot(player);
        if (key.startsWith(CRATE_KEYS)) {
            return Long.toString(data.crateKeys().getOrDefault(key.substring(CRATE_KEYS.length()), 0L));
        }
        return switch (key) {
            case "balance" -> plainMoney(live(LiveStat.MONEY_CENTS, player, data.moneyCents()));
            case "balance_formatted" -> Formats.shortMoney(live(LiveStat.MONEY_CENTS, player, data.moneyCents()));
            case "shards" -> Long.toString(live(LiveStat.SHARDS, player, data.shards()));
            case "shards_formatted" -> Formats.number(live(LiveStat.SHARDS, player, data.shards()));
            case "playtime" -> Formats.duration(live(LiveStat.PLAYTIME_SECONDS, player, data.playtimeSeconds()));
            case "playtime_seconds" ->
                    Long.toString(live(LiveStat.PLAYTIME_SECONDS, player, data.playtimeSeconds()));
            case "kills" -> Long.toString(data.kills());
            case "deaths" -> Long.toString(data.deaths());
            case "kdr" -> String.format(Locale.US, "%.2f",
                    (double) data.kills() / Math.max(1, data.deaths()));
            case "bounty" -> Formats.shortMoney(data.bountyCents());
            case "combat_timer" -> Long.toString(live(LiveStat.COMBAT_SECONDS, player, 0));
            case "afk_zone" -> live(LiveStat.AFK_ZONE, player, 0) == 1 ? "yes" : "no";
            case "friends_online" -> Long.toString(data.friends().stream().filter(online::contains).count());
            case "friends_total" -> Integer.toString(data.friends().size());
            case "team_name" -> data.teamName().isEmpty() ? "None" : data.teamName();
            case "team_tag" -> data.teamTag();
            case "team_bank" -> Formats.shortMoney(data.teamBankCents());
            case "baltop_player_rank" -> rank(data.balanceRank());
            case "playtimetop_player_rank" -> rank(data.playtimeRank());
            default -> null;
        };
    }

    private static Entry entry(List<Entry> entries, int rank) {
        return rank >= 1 && rank <= entries.size() ? entries.get(rank - 1) : null;
    }

    private static String rank(long rank) {
        return rank == 0 ? NONE : Long.toString(rank);
    }

    private static String plainMoney(long cents) {
        return String.format(Locale.US, "%d.%02d", cents / 100, cents % 100);
    }
}
