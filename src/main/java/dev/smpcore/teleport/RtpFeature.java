package dev.smpcore.teleport;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/** /rtp and /rtpq. Candidate chunks are loaded asynchronously before being inspected. */
public final class RtpFeature extends BaseCommand implements Module, Listener {

    private static final List<String> DIMENSIONS = List.of("overworld", "nether", "end");

    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Set<UUID> searching = new HashSet<>();
    private final Set<Material> unsafe = new HashSet<>();
    private UUID queued;

    public RtpFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("rtp", "rtpq");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (String name : plugin.configs().main().getStringList("rtp.unsafe-blocks")) {
            Material material = Material.matchMaterial(name);
            if (material != null) {
                unsafe.add(material);
            }
        }
    }

    private World world(String dimension) {
        String name = plugin.configs().main().getString("rtp.dimensions." + dimension + ".world");
        return name == null ? null : plugin.getServer().getWorld(name);
    }

    private boolean solidAndSafe(Block block) {
        return block.getType().isSolid() && !unsafe.contains(block.getType());
    }

    private boolean open(Block block) {
        return block.isPassable() && !block.isLiquid() && !unsafe.contains(block.getType());
    }

    /** The standing position in this column, or null if there is no safe one. The chunk must be loaded. */
    private Location safeSpot(World world, int x, int z) {
        Block ground = null;
        if (world.getEnvironment() == World.Environment.NETHER) {
            // Search air pockets below the roof.
            for (int y = 117; y > world.getMinHeight() + 1; y--) {
                Block block = world.getBlockAt(x, y, z);
                if (solidAndSafe(block) && open(block.getRelative(0, 1, 0)) && open(block.getRelative(0, 2, 0))) {
                    ground = block;
                    break;
                }
            }
        } else {
            Block highest = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING);
            if (highest.getY() > world.getMinHeight() && solidAndSafe(highest)
                    && open(highest.getRelative(0, 1, 0)) && open(highest.getRelative(0, 2, 0))
                    && (world.getEnvironment() != World.Environment.THE_END || highest.getType() == Material.END_STONE)) {
                ground = highest;
            }
        }
        if (ground == null) {
            return null;
        }
        Location spot = ground.getLocation().add(0.5, 1, 0.5);
        spot.setYaw(ThreadLocalRandom.current().nextFloat() * 360 - 180);
        return world.getWorldBorder().isInside(spot) ? spot : null;
    }

    private int[] randomColumn(String dimension) {
        ConfigurationSection section =
                plugin.configs().main().getConfigurationSection("rtp.dimensions." + dimension);
        double min = Math.max(0, section.getDouble("min-radius", 500));
        double max = Math.max(min + 1, section.getDouble("max-radius", 5000));
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double angle = random.nextDouble(Math.PI * 2);
        // Square root keeps the landing density even across the ring.
        double radius = Math.sqrt(random.nextDouble(min * min, max * max));
        return new int[]{(int) (Math.cos(angle) * radius), (int) (Math.sin(angle) * radius)};
    }

    /** Looks for {@code count} safe spots spaced along x, all within one chunk load. */
    private void search(World world, String dimension, int separation, int attemptsLeft,
                        Consumer<List<Location>> done) {
        if (attemptsLeft <= 0) {
            done.accept(List.of());
            return;
        }
        int[] column = randomColumn(dimension);
        // Keep both positions inside the same chunk or its neighbour.
        world.getChunkAtAsync(column[0] >> 4, column[1] >> 4, true)
                .thenCompose(first -> world.getChunkAtAsync((column[0] + separation) >> 4, column[1] >> 4, true))
                .thenAccept(second -> {
                    if (!plugin.isEnabled()) {
                        return;
                    }
                    Location spot = safeSpot(world, column[0], column[1]);
                    if (spot != null && separation == 0) {
                        done.accept(List.of(spot));
                        return;
                    }
                    if (spot != null) {
                        Location other = safeSpot(world, column[0] + separation, column[1]);
                        if (other != null && Math.abs(other.getY() - spot.getY()) <= 6) {
                            done.accept(List.of(spot, other));
                            return;
                        }
                    }
                    // Deferred so that already generated chunks cannot recurse deeply.
                    plugin.getServer().getScheduler().runTask(plugin,
                            () -> search(world, dimension, separation, attemptsLeft - 1, done));
                });
    }

    private int attempts() {
        return Math.max(1, plugin.configs().main().getInt("rtp.max-attempts", 24));
    }

    private void rtp(Player player, String dimension) {
        World world = world(dimension);
        if (world == null) {
            Messages.send(player, "<red>Random teleport is not available in that dimension.");
            return;
        }
        UUID id = player.getUniqueId();
        long wait = cooldowns.getOrDefault(id, 0L) - System.currentTimeMillis();
        if (wait > 0) {
            Messages.send(player, "<red>Wait " + Formats.duration((wait + 999) / 1000) + " before using /rtp again.");
            return;
        }
        if (!plugin.teleports().allowed(player) || !searching.add(id)) {
            return;
        }
        Messages.send(player, "<gray>Looking for a safe place...");
        search(world, dimension, 0, attempts(), spots -> {
            searching.remove(id);
            if (!player.isOnline()) {
                return;
            }
            if (spots.isEmpty()) {
                Messages.send(player, "<red>No safe place found. Try again.");
                return;
            }
            plugin.teleports().teleport(player, "rtp", spots::getFirst, () -> cooldowns.put(id,
                    System.currentTimeMillis()
                            + plugin.configs().main().getLong("rtp.cooldown-seconds", 60) * 1000));
        });
    }

    private void queue(Player player) {
        UUID id = player.getUniqueId();
        if (id.equals(queued)) {
            queued = null;
            Messages.send(player, "<yellow>You left the random teleport queue.");
            return;
        }
        if (!plugin.teleports().allowed(player)) {
            return;
        }
        Player opponent = queued == null ? null : plugin.getServer().getPlayer(queued);
        if (opponent == null) {
            queued = id;
            Messages.send(player, "<green>Queued. You will be matched with the next player; /rtpq again to leave.");
            plugin.getServer().broadcast(Text.mm("<gold><name></gold> <gray>is waiting in <yellow>/rtpq</yellow>.",
                    Messages.value("name", player.getName())));
            return;
        }
        queued = null;
        World world = world("overworld");
        if (world == null) {
            Messages.send(player, "<red>Random teleport is not available.");
            return;
        }
        int separation = Math.clamp(plugin.configs().main().getInt("rtp-queue.separation-blocks", 12), 2, 16);
        Messages.send(player, "<green>Matched with <name>!", Messages.value("name", opponent.getName()));
        Messages.send(opponent, "<green>Matched with <name>!", Messages.value("name", player.getName()));
        search(world, "overworld", separation, attempts() * 2, spots -> {
            if (!player.isOnline() || !opponent.isOnline()) {
                return;
            }
            if (spots.size() < 2) {
                Messages.send(player, "<red>No safe arena found. Queue again.");
                Messages.send(opponent, "<red>No safe arena found. Queue again.");
                return;
            }
            // Both checks happen before either moves, so nobody is sent in alone.
            if (!plugin.teleports().allowed(player) || !plugin.teleports().allowed(opponent)) {
                return;
            }
            Location first = spots.get(0);
            Location second = spots.get(1);
            first.setDirection(second.toVector().subtract(first.toVector()));
            second.setDirection(first.toVector().subtract(second.toVector()));
            first.setPitch(0);
            second.setPitch(0);
            player.teleportAsync(first);
            opponent.teleportAsync(second);
        });
    }

    private final class SelectorMenu extends Menu {

        SelectorMenu(Player player) {
            super(3, Text.mm("<dark_green>Random Teleport"));
            choice(player, 11, Material.GRASS_BLOCK, "<green>Overworld", "overworld");
            choice(player, 13, Material.NETHERRACK, "<red>Nether", "nether");
            choice(player, 15, Material.END_STONE, "<light_purple>The End", "end");
        }

        private void choice(Player player, int slot, Material icon, String name, String dimension) {
            button(slot, Items.icon(icon, name, "<yellow>Click to teleport"), click -> {
                player.closeInventory();
                rtp(player, dimension);
            });
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (id.equals(queued)) {
            queued = null;
        }
        searching.remove(id);
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (command.equals("rtpq")) {
            queue(player);
            return true;
        }
        if (args.length == 0) {
            plugin.menus().open(player, new SelectorMenu(player));
            return true;
        }
        String dimension = args[0].toLowerCase(Locale.ROOT);
        if (!DIMENSIONS.contains(dimension)) {
            return false;
        }
        rtp(player, dimension);
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return command.equals("rtp") && args.length == 1 ? DIMENSIONS : List.of();
    }
}
