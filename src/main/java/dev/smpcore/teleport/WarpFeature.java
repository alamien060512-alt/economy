package dev.smpcore.teleport;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Items;
import dev.smpcore.util.Locations;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** /warp, /setwarp, /delwarp, /spawn, /setspawn and /afk. */
public final class WarpFeature extends BaseCommand implements Module {

    private static final int PER_PAGE = 45;

    private record Warp(String name, StoredLocation location, Material icon, String displayName, boolean fixed) {
    }

    private final Map<String, Warp> warps = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    public WarpFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("warp", "setwarp", "delwarp", "spawn", "setspawn", "afk");
        loadConfigured();
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<Warp> stored = new ArrayList<>();
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT name, world, x, y, z, yaw, pitch, icon FROM warps");
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    stored.add(new Warp(result.getString(1), StoredLocation.read(result, 2),
                            material(result.getString(8)), null, false));
                }
            }
            return stored;
        }), stored -> stored.forEach(warp -> warps.putIfAbsent(warp.name(), warp)));
    }

    private void loadConfigured() {
        ConfigurationSection section = plugin.configs().get(ConfigFile.WARPS).getConfigurationSection("warps");
        if (section == null) {
            return;
        }
        for (String name : section.getKeys(false)) {
            ConfigurationSection entry = section.getConfigurationSection(name);
            if (entry == null || entry.getString("world") == null) {
                plugin.getLogger().warning("warps.yml: ignoring incomplete warp " + name);
                continue;
            }
            warps.put(name, new Warp(name, new StoredLocation(entry.getString("world"), entry.getDouble("x"),
                    entry.getDouble("y"), entry.getDouble("z"), (float) entry.getDouble("yaw"),
                    (float) entry.getDouble("pitch")), material(entry.getString("icon")),
                    entry.getString("display-name"), true));
        }
    }

    private static Material material(String name) {
        Material material = name == null ? null : Material.matchMaterial(name);
        return material == null || !material.isItem() ? Material.ENDER_PEARL : material;
    }

    private void visit(Player player, Warp warp) {
        plugin.teleports().teleport(player, "warp", () -> warp.location().toLocation());
    }

    private Location spawn() {
        Location configured = Locations.read(plugin.configs().main(), "spawn");
        return configured != null ? configured
                : plugin.getServer().getWorlds().getFirst().getSpawnLocation().add(0.5, 0, 0.5);
    }

    private final class WarpMenu extends Menu {

        WarpMenu(Player player, int page) {
            super(6, Text.mm(plugin.configs().get(ConfigFile.WARPS).getString("gui-title", "<dark_gray>Server Warps")));
            List<Warp> all = List.copyOf(warps.values());
            for (int i = 0; i < PER_PAGE && page * PER_PAGE + i < all.size(); i++) {
                Warp warp = all.get(page * PER_PAGE + i);
                Component name = Items.line(warp.displayName() != null ? warp.displayName()
                        : "<aqua>" + warp.name());
                button(i, Items.icon(org.bukkit.inventory.ItemStack.of(warp.icon()), name,
                        List.of(Items.line("<yellow>Click to warp"))), click -> {
                    player.closeInventory();
                    visit(player, warp);
                });
            }
            pageButtons(page, all.size() > (page + 1) * PER_PAGE,
                    next -> plugin.menus().open(player, new WarpMenu(player, next)));
        }
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (command.equals("delwarp")) {
            if (args.length != 1) {
                return false;
            }
            Warp warp = warps.get(args[0]);
            if (warp == null || warp.fixed()) {
                Messages.send(sender, "<red>No such warp. Warps from warps.yml are removed by editing that file.");
                return true;
            }
            warps.remove(args[0]);
            plugin.database().update("DELETE FROM warps WHERE name = ?", warp.name());
            Messages.send(sender, "<yellow>Warp <name> deleted.", Messages.value("name", warp.name()));
            return true;
        }
        if (player == null) {
            return true;
        }
        switch (command) {
            case "warp" -> {
                if (args.length == 0) {
                    plugin.menus().open(player, new WarpMenu(player, 0));
                } else if (warps.containsKey(args[0])) {
                    visit(player, warps.get(args[0]));
                } else {
                    Messages.send(player, "<red>No such warp.");
                }
            }
            case "setwarp" -> {
                if (args.length != 1 || !args[0].matches("[A-Za-z0-9_-]{1,24}")) {
                    return false;
                }
                String name = args[0].toLowerCase(Locale.ROOT);
                Warp existing = warps.get(name);
                if (existing != null && existing.fixed()) {
                    Messages.send(player, "<red>That warp is defined in warps.yml.");
                    return true;
                }
                StoredLocation here = StoredLocation.of(player.getLocation());
                Material held = player.getInventory().getItemInMainHand().getType();
                Material icon = held.isAir() ? Material.ENDER_PEARL : held;
                warps.put(name, new Warp(name, here, icon, null, false));
                plugin.database().update("""
                        INSERT INTO warps (name, world, x, y, z, yaw, pitch, icon) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT(name) DO UPDATE SET world = excluded.world, x = excluded.x, y = excluded.y,
                            z = excluded.z, yaw = excluded.yaw, pitch = excluded.pitch, icon = excluded.icon""",
                        name, here.world(), here.x(), here.y(), here.z(), here.yaw(), here.pitch(), icon.name());
                Messages.send(player, "<green>Warp <name> set.", Messages.value("name", name));
            }
            case "setspawn" -> {
                Locations.write(plugin.configs().main(), "spawn", player.getLocation());
                plugin.configs().save(ConfigFile.MAIN);
                player.getWorld().setSpawnLocation(player.getLocation());
                Messages.send(player, "<green>Spawn set.");
            }
            case "spawn" -> plugin.teleports().teleport(player, "spawn", this::spawn);
            default -> {
                if (plugin.afk().spawnPoint() == null) {
                    Messages.send(player, "<red>The AFK zone has no spawn point yet.");
                } else {
                    plugin.teleports().teleport(player, "afk", () -> plugin.afk().spawnPoint());
                }
            }
        }
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return args.length == 1 && (command.equals("warp") || command.equals("delwarp"))
                ? List.copyOf(warps.keySet()) : List.of();
    }
}
