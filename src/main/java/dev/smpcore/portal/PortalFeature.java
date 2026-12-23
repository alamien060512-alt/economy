package dev.smpcore.portal;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.util.BlockKey;
import dev.smpcore.util.Messages;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Nether portals that run a command on entry instead of teleporting. Set up with /portalcmd. */
public final class PortalFeature extends BaseCommand implements Module, Listener {

    private static final String PATH = "portal-commands";
    private static final String CONSOLE = "console:";
    private static final int MAX_BLOCKS = 500;

    /** Portal block to the id of its entry. */
    private final Map<BlockKey, String> blocks = new HashMap<>();
    private final Map<String, String> commands = new HashMap<>();
    /** Players currently standing in a command portal, so the command runs once per entry. */
    private final Map<UUID, String> inside = new HashMap<>();

    public PortalFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("portalcmd");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        load();
    }

    private void load() {
        blocks.clear();
        commands.clear();
        ConfigurationSection section = plugin.configs().main().getConfigurationSection(PATH);
        if (section == null) {
            return;
        }
        for (String id : section.getKeys(false)) {
            String world = section.getString(id + ".world");
            String command = section.getString(id + ".command");
            if (world == null || command == null) {
                continue;
            }
            commands.put(id, command);
            for (String position : section.getStringList(id + ".blocks")) {
                String[] parts = position.split(",");
                blocks.put(new BlockKey(world, Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                        Integer.parseInt(parts[2])), id);
            }
        }
    }

    /** The command portal the entity is touching, or null. */
    private String touching(Entity entity, BoundingBox box) {
        String world = entity.getWorld().getName();
        for (int x = floor(box.getMinX()); x <= floor(box.getMaxX()); x++) {
            for (int y = floor(box.getMinY()); y <= floor(box.getMaxY()); y++) {
                for (int z = floor(box.getMinZ()); z <= floor(box.getMaxZ()); z++) {
                    String id = blocks.get(new BlockKey(world, x, y, z));
                    // A registered position only counts while a portal block is still there.
                    if (id != null && entity.getWorld().getBlockAt(x, y, z).getType() == Material.NETHER_PORTAL) {
                        return id;
                    }
                }
            }
        }
        return null;
    }

    private static int floor(double value) {
        return (int) Math.floor(value);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (blocks.isEmpty() || !event.hasChangedPosition()) {
            return;
        }
        Player player = event.getPlayer();
        BoundingBox box = player.getBoundingBox().shift(
                event.getTo().toVector().subtract(player.getLocation().toVector()));
        String id = touching(player, box);
        if (id == null) {
            inside.remove(player.getUniqueId());
        } else if (!id.equals(inside.put(player.getUniqueId(), id))) {
            // Run after the move has been applied.
            plugin.getServer().getScheduler().runTask(plugin, () -> run(player, commands.get(id)));
        }
    }

    private void run(Player player, String command) {
        if (command == null || !player.isOnline() || player.isDead()) {
            return;
        }
        String resolved = command.replace("%player%", player.getName());
        if (resolved.startsWith(CONSOLE)) {
            plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                    resolved.substring(CONSOLE.length()).trim());
            return;
        }
        // Walking through a portal would otherwise cancel the warmup of a teleport command.
        plugin.teleports().skipNextWarmup(player.getUniqueId());
        // Sent as if typed, so permissions, the combat tag and freezing all apply.
        player.chat("/" + resolved);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        Player player = event.getPlayer();
        if (touching(player, player.getBoundingBox()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityPortal(EntityPortalEvent event) {
        if (touching(event.getEntity(), event.getEntity().getBoundingBox()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        inside.remove(event.getPlayer().getUniqueId());
    }

    /** The portal block the player is looking at or standing in, or null. */
    private static Block targetPortal(Player player) {
        RayTraceResult hit = player.rayTraceBlocks(6, FluidCollisionMode.NEVER);
        if (hit != null && hit.getHitBlock() != null && hit.getHitBlock().getType() == Material.NETHER_PORTAL) {
            return hit.getHitBlock();
        }
        Block feet = player.getLocation().getBlock();
        return feet.getType() == Material.NETHER_PORTAL ? feet : null;
    }

    /** Every portal block connected to the start. */
    private static Set<Block> connected(Block start) {
        Set<Block> found = new LinkedHashSet<>();
        ArrayDeque<Block> queue = new ArrayDeque<>(List.of(start));
        while (!queue.isEmpty() && found.size() < MAX_BLOCKS) {
            Block block = queue.removeFirst();
            if (block.getType() != Material.NETHER_PORTAL || !found.add(block)) {
                continue;
            }
            for (BlockFace face : List.of(BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH,
                    BlockFace.EAST, BlockFace.WEST)) {
                queue.add(block.getRelative(face));
            }
        }
        return found;
    }

    private void save() {
        plugin.configs().save(ConfigFile.MAIN);
        load();
        inside.clear();
    }

    private void set(Player player, String command) {
        Block target = targetPortal(player);
        if (target == null) {
            Messages.send(player, "<red>Look at a nether portal from up close.");
            return;
        }
        Set<Block> portal = connected(target);
        String id = null;
        for (Block block : portal) {
            id = blocks.get(BlockKey.of(block));
            if (id != null) {
                break;
            }
        }
        if (id == null) {
            int next = 1;
            while (commands.containsKey("p" + next)) {
                next++;
            }
            id = "p" + next;
        }
        List<String> positions = new ArrayList<>();
        portal.forEach(block -> positions.add(block.getX() + "," + block.getY() + "," + block.getZ()));
        var config = plugin.configs().main();
        config.set(PATH + "." + id + ".world", target.getWorld().getName());
        config.set(PATH + "." + id + ".command", command);
        config.set(PATH + "." + id + ".blocks", positions);
        save();
        Messages.send(player, "<green>This portal now runs <white><command></white>.",
                Messages.value("command", command));
    }

    private void remove(Player player) {
        Block target = targetPortal(player);
        String id = target == null ? null : blocks.get(BlockKey.of(target));
        if (id == null) {
            Messages.send(player, "<red>Look at a command portal from up close.");
            return;
        }
        plugin.configs().main().set(PATH + "." + id, null);
        save();
        Messages.send(player, "<yellow>That portal no longer runs a command.");
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
            if (commands.isEmpty()) {
                Messages.send(sender, "<gray>No command portals.");
            }
            blocks.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getValue,
                    Map.Entry::getKey, (first, second) -> first, java.util.TreeMap::new)).forEach((id, at) ->
                    Messages.send(sender, "<gray><id>: <white><command></white> <dark_gray>(<at>)",
                            Messages.value("id", id), Messages.value("command", commands.get(id)),
                            Messages.value("at", at.world() + " " + at.x() + " " + at.y() + " " + at.z())));
            return true;
        }
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("remove")) {
            remove(player);
            return true;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("set")) {
            String line = String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
            set(player, line.startsWith("/") ? line.substring(1) : line);
            return true;
        }
        return false;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return args.length == 1 ? List.of("set", "remove", "list") : List.of();
    }
}
