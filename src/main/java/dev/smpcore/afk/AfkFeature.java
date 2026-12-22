package dev.smpcore.afk;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.placeholder.LiveStat;
import dev.smpcore.setting.Setting;
import dev.smpcore.util.Locations;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The AFK region and the playtime shard rewards. */
public final class AfkFeature extends BaseCommand implements Module, Listener {

    private final Map<UUID, Integer> zoneSeconds = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> normalSeconds = new ConcurrentHashMap<>();
    private final Set<UUID> inZone = ConcurrentHashMap.newKeySet();

    public AfkFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("setafkzone");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.placeholders().setLiveSource(LiveStat.AFK_ZONE,
                id -> OptionalLong.of(inZone.contains(id) ? 1 : 0));
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    /** The /afk destination, or null if it has not been set. */
    public Location spawnPoint() {
        return Locations.read(plugin.configs().main(), "afk-zone.spawn");
    }

    public boolean isInZone(Location location) {
        Location first = Locations.read(plugin.configs().main(), "afk-zone.pos1");
        Location second = Locations.read(plugin.configs().main(), "afk-zone.pos2");
        if (first == null || second == null || !first.getWorld().equals(second.getWorld())
                || !first.getWorld().equals(location.getWorld())) {
            return false;
        }
        return between(location.getBlockX(), first.getBlockX(), second.getBlockX())
                && between(location.getBlockY(), first.getBlockY(), second.getBlockY())
                && between(location.getBlockZ(), first.getBlockZ(), second.getBlockZ());
    }

    private static boolean between(int value, int first, int second) {
        return value >= Math.min(first, second) && value <= Math.max(first, second);
    }

    private void tick() {
        int zoneInterval = Math.max(1, plugin.configs().main().getInt("shards.afk-zone-interval-seconds", 60));
        int normalInterval = Math.max(1, plugin.configs().main().getInt("shards.normal-interval-seconds", 600));
        long amount = Math.max(0, plugin.configs().main().getLong("shards.amount", 1));
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            boolean inside = isInZone(player.getLocation());
            if (inside) {
                inZone.add(id);
            } else {
                inZone.remove(id);
            }
            Map<UUID, Integer> progress = inside ? zoneSeconds : normalSeconds;
            int interval = inside ? zoneInterval : normalInterval;
            int seconds = progress.merge(id, 1, Integer::sum);
            boolean actionBar = plugin.settings().enabled(id, Setting.ACTION_BAR);
            if (seconds >= interval) {
                progress.put(id, 0);
                award(player, amount);
            } else if (inside && actionBar) {
                player.sendActionBar(Text.mm("<light_purple>AFK Zone <dark_gray>| <gray>next shard in <white>"
                        + (interval - seconds) + "s"));
            }
        }
    }

    private void award(Player player, long amount) {
        if (amount == 0) {
            return;
        }
        UUID id = player.getUniqueId();
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            ledger.giveShards(id, amount);
            return null;
        }), ignored -> {
            if (player.isOnline() && plugin.settings().enabled(id, Setting.ACTION_BAR)) {
                player.sendActionBar(Text.mm("<light_purple>+" + amount + " Shard" + (amount == 1 ? "" : "s")));
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        zoneSeconds.remove(id);
        normalSeconds.remove(id);
        inZone.remove(id);
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        String point = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "";
        if (!List.of("pos1", "pos2", "spawn").contains(point)) {
            return false;
        }
        Locations.write(plugin.configs().main(), "afk-zone." + point, player.getLocation());
        plugin.configs().save(ConfigFile.MAIN);
        Messages.send(player, "<green>AFK zone " + point + " saved.");
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return args.length == 1 ? List.of("pos1", "pos2", "spawn") : List.of();
    }
}
