package dev.smpcore.teleport;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.database.TradeException;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

/** /home, /sethome, /delhome and the home slot menu. Slots are numbered from one. */
public final class HomeFeature extends BaseCommand implements Module {

    private record Home(int slot, String name, StoredLocation location) {
    }

    public HomeFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("home", "sethome", "delhome");
    }

    private int maxSlots() {
        return Math.clamp(plugin.configs().main().getInt("homes.max-slots", 9), 1, 9);
    }

    private int unlocked(Player player) {
        int slots = Math.max(0, plugin.configs().main().getInt("homes.default-slots", 2));
        for (int count = slots + 1; count <= maxSlots(); count++) {
            if (player.hasPermission("core.homes." + count)) {
                slots = count;
            }
        }
        return Math.min(slots, maxSlots());
    }

    private static Map<Integer, Home> load(Connection connection, UUID owner) throws SQLException {
        Map<Integer, Home> homes = new TreeMap<>();
        try (PreparedStatement statement = DatabaseManager.prepare(connection,
                "SELECT slot, name, world, x, y, z, yaw, pitch FROM homes WHERE uuid = ?", owner.toString());
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                homes.put(result.getInt(1),
                        new Home(result.getInt(1), result.getString(2), StoredLocation.read(result, 3)));
            }
        }
        return homes;
    }

    private void withHomes(Player player, Consumer<Map<Integer, Home>> action) {
        UUID id = player.getUniqueId();
        plugin.tasks().then(plugin.database().transaction(connection -> load(connection, id)), homes -> {
            if (player.isOnline()) {
                action.accept(homes);
            }
        }, failure -> Messages.error(player, failure));
    }

    /** Finds a home by slot number or name. */
    private static Home find(Map<Integer, Home> homes, String input) {
        for (Home home : homes.values()) {
            if (home.name().equalsIgnoreCase(input) || Integer.toString(home.slot()).equals(input)) {
                return home;
            }
        }
        return null;
    }

    private void visit(Player player, Home home) {
        plugin.teleports().teleport(player, "home", () -> home.location().toLocation());
    }

    private void set(Player player, String input, Runnable done) {
        if (!player.getWorld().getWorldBorder().isInside(player.getLocation())) {
            Messages.send(player, "<red>You cannot set a home outside the world border.");
            return;
        }
        UUID id = player.getUniqueId();
        StoredLocation here = StoredLocation.of(player.getLocation());
        int unlocked = unlocked(player);
        int maxLength = plugin.configs().main().getInt("homes.max-name-length", 16);
        if (input != null && (!input.matches("[A-Za-z0-9_-]+") || input.length() > maxLength)) {
            Messages.send(player, "<red>Home names use letters, numbers, _ and -, up to " + maxLength + " characters.");
            return;
        }
        plugin.tasks().then(plugin.database().transaction(connection -> {
            Map<Integer, Home> homes = load(connection, id);
            int slot;
            String name;
            if (input != null && input.matches("\\d{1,2}")) {
                slot = Integer.parseInt(input);
                name = homes.containsKey(slot) ? homes.get(slot).name() : "home" + slot;
            } else {
                Home existing = input == null ? null : find(homes, input);
                if (existing != null) {
                    slot = existing.slot();
                    name = existing.name();
                } else {
                    slot = 1;
                    while (homes.containsKey(slot)) {
                        slot++;
                    }
                    name = input == null ? "home" + slot : input;
                }
            }
            if (slot < 1 || slot > unlocked) {
                throw new TradeException("<red>You have " + unlocked + " home slots unlocked.");
            }
            DatabaseManager.execute(connection, """
                    INSERT INTO homes (uuid, slot, name, world, x, y, z, yaw, pitch)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(uuid, slot) DO UPDATE SET name = excluded.name, world = excluded.world,
                        x = excluded.x, y = excluded.y, z = excluded.z, yaw = excluded.yaw, pitch = excluded.pitch""",
                    id.toString(), slot, name, here.world(), here.x(), here.y(), here.z(), here.yaw(), here.pitch());
            return name;
        }), name -> {
            Messages.send(player, "<green>Home <name> set.", Messages.value("name", name));
            done.run();
        }, failure -> Messages.error(player, failure));
    }

    private void delete(Player player, Home home, Runnable done) {
        plugin.tasks().then(plugin.database().update("DELETE FROM homes WHERE uuid = ? AND slot = ?",
                player.getUniqueId().toString(), home.slot()), ignored -> {
            Messages.send(player, "<yellow>Home <name> deleted.", Messages.value("name", home.name()));
            done.run();
        }, failure -> Messages.error(player, failure));
    }

    private void menu(Player player) {
        withHomes(player, homes -> plugin.menus().open(player, new HomeMenu(player, homes)));
    }

    private final class HomeMenu extends Menu {

        HomeMenu(Player player, Map<Integer, Home> homes) {
            super(3, Text.mm("<dark_aqua>Your Homes"));
            int unlocked = unlocked(player);
            for (int index = 0; index < maxSlots(); index++) {
                int slot = index + 1;
                Home home = homes.get(slot);
                if (slot > unlocked) {
                    button(9 + index, Items.icon(Material.RED_STAINED_GLASS_PANE, "<red>Slot " + slot + " locked",
                            "<gray>Requires <white>core.homes." + slot), null);
                } else if (home == null) {
                    button(9 + index, Items.icon(Material.GRAY_BED, "<gray>Slot " + slot + " empty",
                            "<yellow>Click to set a home here"),
                            click -> set(player, Integer.toString(slot), () -> menu(player)));
                } else {
                    button(9 + index, Items.icon(Material.LIGHT_BLUE_BED, "<aqua>" + home.name(),
                            "<gray>" + home.location().world() + " " + (int) Math.floor(home.location().x()) + ", "
                                    + (int) Math.floor(home.location().y()) + ", "
                                    + (int) Math.floor(home.location().z()),
                            "<yellow>Left-click to teleport", "<red>Right-click to delete"), click -> {
                        if (click == ClickType.LEFT) {
                            player.closeInventory();
                            visit(player, home);
                        } else if (click == ClickType.RIGHT) {
                            delete(player, home, () -> menu(player));
                        }
                    });
                }
            }
        }
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        if (args.length > 1) {
            return false;
        }
        switch (command) {
            case "sethome" -> set(player, args.length == 0 ? null : args[0], () -> {
            });
            case "delhome" -> {
                if (args.length == 0) {
                    return false;
                }
                withHomes(player, homes -> {
                    Home home = find(homes, args[0]);
                    if (home == null) {
                        Messages.send(player, "<red>You have no such home.");
                    } else {
                        delete(player, home, () -> {
                        });
                    }
                });
            }
            default -> {
                if (args.length == 0) {
                    menu(player);
                } else {
                    withHomes(player, homes -> {
                        Home home = find(homes, args[0]);
                        if (home == null) {
                            Messages.send(player, "<red>You have no such home.");
                        } else if (home.slot() > unlocked(player)) {
                            Messages.send(player, "<red>That home slot is locked.");
                        } else {
                            visit(player, home);
                        }
                    });
                }
            }
        }
        return true;
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        return args.length == 1 ? List.of("1", "2", "3", "4", "5", "6", "7", "8", "9").subList(0, maxSlots())
                : List.of();
    }
}
