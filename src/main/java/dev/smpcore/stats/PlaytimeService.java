package dev.smpcore.stats;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.economy.Stat;
import dev.smpcore.placeholder.LiveStat;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Leaderboards;
import dev.smpcore.util.Messages;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Playtime, kill, death and mining counters, plus /playtime and /playtimetop. */
public final class PlaytimeService extends BaseCommand implements Module, Listener {

    /** Stored seconds plus the start of the not yet saved stretch. */
    private record Session(long savedSeconds, long sinceNanos) {
        long total(long now) {
            return savedSeconds + (now - sinceNanos) / 1_000_000_000L;
        }
    }

    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Long> mined = new HashMap<>();

    public PlaytimeService(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("playtime", "playtimetop");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.players().onReady(this::begin);
        plugin.placeholders().setLiveSource(LiveStat.PLAYTIME_SECONDS, id -> {
            Session session = sessions.get(id);
            return session == null ? OptionalLong.empty() : OptionalLong.of(session.total(System.nanoTime()));
        });
        long period = Math.max(10, plugin.configs().main().getInt("playtime.autosave-seconds", 60)) * 20L;
        plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> List.copyOf(sessions.keySet()).forEach(this::save), period, period);
    }

    @Override
    public void disable() {
        List.copyOf(sessions.keySet()).forEach(this::save);
        sessions.clear();
    }

    private void begin(Player player) {
        UUID id = player.getUniqueId();
        long joinedAt = System.nanoTime();
        plugin.tasks().then(plugin.database().transaction(connection -> {
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT playtime_seconds FROM stats WHERE uuid = ?", id.toString());
                 ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getLong(1) : 0L;
            }
        }), seconds -> {
            if (player.isOnline()) {
                sessions.putIfAbsent(id, new Session(seconds, joinedAt));
            }
        });
    }

    private void save(UUID id) {
        Session session = sessions.get(id);
        if (session != null) {
            long seconds = (System.nanoTime() - session.sinceNanos()) / 1_000_000_000L;
            if (seconds > 0) {
                // The sub-second remainder stays in the session so it is not lost.
                sessions.put(id, new Session(session.savedSeconds() + seconds,
                        session.sinceNanos() + seconds * 1_000_000_000L));
                add(id, Stat.PLAYTIME_SECONDS, seconds);
            }
        }
        Long blocks = mined.remove(id);
        if (blocks != null) {
            add(id, Stat.BLOCKS_MINED, blocks);
        }
    }

    private void add(UUID id, Stat stat, long delta) {
        plugin.economy().execute(ledger -> {
            ledger.stat(id, stat, delta);
            return null;
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        save(id);
        sessions.remove(id);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getPlayer();
        add(victim.getUniqueId(), Stat.DEATHS, 1);
        Player killer = victim.getKiller();
        if (killer != null && !killer.equals(victim)) {
            add(killer.getUniqueId(), Stat.KILLS, 1);
            plugin.placeholders().reload(killer.getUniqueId());
        }
        plugin.placeholders().reload(victim.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        mined.merge(event.getPlayer().getUniqueId(), 1L, Long::sum);
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        if (command.equals("playtimetop")) {
            List.copyOf(sessions.keySet()).forEach(this::save);
            Leaderboards.show(plugin, sender, Leaderboards.Board.PLAYTIME, args);
            return true;
        }
        if (args.length == 0) {
            Player player = requirePlayer(sender);
            if (player != null) {
                Session session = sessions.get(player.getUniqueId());
                Messages.send(player, "<gray>Playtime: <yellow><time>", Messages.value("time",
                        Formats.duration(session == null ? 0 : session.total(System.nanoTime()))));
            }
            return true;
        }
        withPlayer(sender, args[0], target -> {
            save(target.uuid());
            plugin.tasks().then(plugin.database().transaction(connection -> {
                try (PreparedStatement statement = DatabaseManager.prepare(connection,
                        "SELECT playtime_seconds FROM stats WHERE uuid = ?", target.uuid().toString());
                     ResultSet result = statement.executeQuery()) {
                    return result.next() ? result.getLong(1) : 0L;
                }
            }), seconds -> Messages.send(sender, "<gray><name>'s playtime: <yellow><time>",
                    Messages.value("name", target.name()), Messages.value("time", Formats.duration(seconds))));
        });
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return command.equals("playtime") && args.length == 1 ? onlineNames(sender) : List.of();
    }
}
