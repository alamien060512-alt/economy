package dev.smpcore.settings;

import com.destroystokyo.paper.event.entity.PhantomPreSpawnEvent;
import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.menu.Menu;
import dev.smpcore.setting.PrivacyTier;
import dev.smpcore.setting.Setting;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.inventory.ItemStack;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The /settings menu and the gameplay settings no other module owns. */
public final class SettingsFeature extends BaseCommand implements Module, Listener {

    private record Option(Setting setting, Material icon, String name, String description, boolean tiered) {
    }

    private record Category(String name, Material icon, List<Option> options) {
    }

    private record Friend(UUID id, String name) {
    }

    private static final int FRIENDS_PER_PAGE = 36;

    private static final List<Category> CATEGORIES = List.of(
            new Category("Scoreboard & HUD", Material.OAK_SIGN, List.of(
                    option(Setting.SCOREBOARD, Material.OAK_SIGN, "Scoreboard", "Show the sidebar"),
                    option(Setting.MONEY_NAMETAGS, Material.NAME_TAG, "Money nametags", "Balances below names"),
                    option(Setting.ITEM_WORTH_LORE, Material.EMERALD, "Item worth", "Sell value on items"),
                    option(Setting.ACTION_BAR, Material.PAPER, "Action bar", "AFK and shard notices"),
                    option(Setting.KILL_DEATH_MESSAGES, Material.SKELETON_SKULL, "Death messages",
                            "See kill and death messages"),
                    option(Setting.BOUNTY_ALERTS, Material.TARGET, "Bounty alerts", "See new bounties"))),
            new Category("Gameplay", Material.GRASS_BLOCK, List.of(
                    option(Setting.DESTROY_PEARLS_ON_DEATH, Material.ENDER_PEARL, "Destroy pearls on death",
                            "Remove your thrown pearls when you die"),
                    option(Setting.MOB_SPAWNING, Material.ZOMBIE_HEAD, "Mob spawning",
                            "Hostile mobs may spawn around you"),
                    option(Setting.PHANTOM_SPAWNING, Material.PHANTOM_MEMBRANE, "Phantom spawning",
                            "Phantoms may hunt you"),
                    option(Setting.AUTO_PICKUP, Material.HOPPER, "Auto pickup", "Mined blocks go to your inventory"),
                    tiered(Setting.PAY, Material.GOLD_INGOT, "Payments", "Who may /pay you"))),
            new Category("PvP", Material.DIAMOND_SWORD, List.of(
                    option(Setting.FAST_CRYSTAL, Material.END_CRYSTAL, "Fast crystal",
                            "Crystals vanish as soon as you hit them"),
                    option(Setting.MINIMAL_PARTICLES, Material.GUNPOWDER, "Minimal particles",
                            "Reduce explosion particles"),
                    option(Setting.COMBAT_TIMER, Material.CLOCK, "Combat timer", "Show your combat countdown"),
                    option(Setting.KILL_EFFECTS, Material.LIGHTNING_ROD, "Kill effects", "Lightning when you kill"),
                    option(Setting.LOW_GEAR_ALERT, Material.TOTEM_OF_UNDYING, "Low gear alert",
                            "Warn about armor and totems"))),
            new Category("Chat", Material.WRITABLE_BOOK, List.of(
                    option(Setting.PUBLIC_CHAT, Material.PAPER, "Public chat", "Send and see public chat"),
                    tiered(Setting.DIRECT_MESSAGES, Material.FEATHER, "Direct messages", "Who may message you"),
                    option(Setting.SHARE_BROADCASTS, Material.ITEM_FRAME, "Share broadcasts", "See /share posts"),
                    option(Setting.MENTION_SOUND, Material.BELL, "Mention sound", "Ping when your name is said"))),
            new Category("Teleport", Material.ENDER_EYE, List.of(
                    option(Setting.TPA_AUTO_ACCEPT, Material.ENDER_PEARL, "TPA auto-accept",
                            "Let anyone allowed teleport to you"),
                    option(Setting.TPAHERE_AUTO_ACCEPT, Material.LEAD, "TPAHere auto-accept",
                            "Teleport to others when asked"),
                    tiered(Setting.TPA_REQUESTS, Material.COMPASS, "Teleport requests", "Who may send requests"))));

    private static Option option(Setting setting, Material icon, String name, String description) {
        return new Option(setting, icon, name, description, false);
    }

    private static Option tiered(Setting setting, Material icon, String name, String description) {
        return new Option(setting, icon, name, description, true);
    }

    public SettingsFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("settings");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    private String state(UUID player, Option option) {
        if (option.tiered()) {
            return switch (plugin.settings().tier(player, option.setting())) {
                case ANYONE -> "<green>ANYONE";
                case FRIENDS -> "<yellow>FRIENDS ONLY";
                case NOBODY -> "<red>NO ONE";
            };
        }
        return plugin.settings().enabled(player, option.setting()) ? "<green>ON" : "<red>OFF";
    }

    private void toggle(Player player, Option option) {
        UUID id = player.getUniqueId();
        String value;
        if (option.tiered()) {
            PrivacyTier next = plugin.settings().tier(id, option.setting()).next();
            value = next.name();
        } else {
            value = Boolean.toString(!plugin.settings().enabled(id, option.setting()));
        }
        plugin.settings().set(id, option.setting(), value);
        if (option.setting() == Setting.ITEM_WORTH_LORE) {
            plugin.getServer().getScheduler().runTask(plugin, player::updateInventory);
        } else if (option.setting() == Setting.SCOREBOARD || option.setting() == Setting.MONEY_NAMETAGS) {
            plugin.hud().refresh(player);
        }
    }

    private final class HubMenu extends Menu {

        HubMenu(Player player) {
            super(3, Text.mm("<dark_gray>Settings"));
            int[] slots = {10, 11, 12, 14, 15};
            for (int i = 0; i < CATEGORIES.size(); i++) {
                Category category = CATEGORIES.get(i);
                button(slots[i], Items.icon(category.icon(), "<gold>" + category.name(), "<yellow>Click to open"),
                        click -> plugin.menus().open(player, new CategoryMenu(player, category)));
            }
            button(16, Items.icon(Material.PLAYER_HEAD, "<gold>Friends", "<yellow>Click to open"),
                    click -> friends(player, 0));
        }
    }

    private final class CategoryMenu extends Menu {

        private final Player player;
        private final Category category;

        CategoryMenu(Player player, Category category) {
            super(3, Text.mm("<dark_gray>" + category.name()));
            this.player = player;
            this.category = category;
            render();
        }

        private void render() {
            int slot = 10;
            for (Option option : category.options()) {
                button(slot++, Items.icon(option.icon(), "<white>" + option.name(),
                        "<gray>" + option.description(), state(player.getUniqueId(), option),
                        "<yellow>Click to change"), click -> {
                    toggle(player, option);
                    render();
                });
            }
            button(22, Items.icon(Material.ARROW, "<gray>Back"),
                    click -> plugin.menus().open(player, new HubMenu(player)));
        }
    }

    private void friends(Player player, int page) {
        List<UUID> ids = plugin.social().friends(player.getUniqueId()).stream().sorted().toList();
        plugin.tasks().then(plugin.database().transaction(connection -> {
            List<Friend> friends = new ArrayList<>();
            for (UUID id : ids) {
                try (PreparedStatement statement = DatabaseManager.prepare(connection,
                        "SELECT name FROM players WHERE uuid = ?", id.toString());
                     ResultSet result = statement.executeQuery()) {
                    friends.add(new Friend(id, result.next() ? result.getString(1) : "Unknown"));
                }
            }
            return friends;
        }), friends -> plugin.menus().open(player, new FriendMenu(player, friends, page)),
                failure -> Messages.error(player, failure));
    }

    private final class FriendMenu extends Menu {

        private final Player player;
        private final List<Friend> friends;
        private final int page;

        FriendMenu(Player player, List<Friend> friends, int page) {
            super(6, Text.mm("<dark_gray>Friend Settings"));
            this.player = player;
            this.friends = friends;
            this.page = page;
            render();
        }

        private void render() {
            clear();
            UUID id = player.getUniqueId();
            for (int i = 0; i < FRIENDS_PER_PAGE && page * FRIENDS_PER_PAGE + i < friends.size(); i++) {
                Friend friend = friends.get(page * FRIENDS_PER_PAGE + i);
                boolean auto = plugin.social().autoAccepts(id, friend.id());
                List<Component> lore = List.of(
                        Items.line("<gray>Auto-accept teleports: " + (auto ? "<green>ON" : "<red>OFF")),
                        Items.line("<yellow>Click to change"));
                button(i, Items.head(friend.id(), friend.name(), Items.line("<white>" + friend.name()), lore),
                        click -> {
                            plugin.social().setAutoAccept(id, friend.id(), !auto);
                            render();
                        });
            }
            global(39, new Option(Setting.PRIVATE_TRANSACTIONS, Material.ENDER_CHEST, "Private transactions",
                    "Hide your purchases from friends", false));
            global(40, new Option(Setting.FRIEND_DEATH_ALERTS, Material.SKELETON_SKULL, "Friend death alerts",
                    "Be told when a friend dies", false));
            global(41, new Option(Setting.FRIEND_JOIN_ALERTS, Material.BELL, "Join and leave alerts",
                    "Be told when friends come and go", false));
            button(49, Items.icon(Material.BARRIER, "<gray>Back"),
                    click -> plugin.menus().open(player, new HubMenu(player)));
            pageButtons(page, friends.size() > (page + 1) * FRIENDS_PER_PAGE,
                    next -> plugin.menus().open(player, new FriendMenu(player, friends, next)));
        }

        private void global(int slot, Option option) {
            button(slot, Items.icon(option.icon(), "<white>" + option.name(), "<gray>" + option.description(),
                    state(player.getUniqueId(), option), "<yellow>Click to change"), click -> {
                toggle(player, option);
                render();
            });
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockDrops(BlockDropItemEvent event) {
        Player player = event.getPlayer();
        if (!plugin.settings().enabled(player.getUniqueId(), Setting.AUTO_PICKUP)) {
            return;
        }
        event.getItems().removeIf(item -> collect(player, item));
    }

    /** Moves a drop into the inventory. Whatever does not fit is left to drop normally. */
    private boolean collect(Player player, Item item) {
        ItemStack stack = item.getItemStack();
        var leftover = player.getInventory().addItem(stack.clone());
        if (leftover.isEmpty()) {
            return true;
        }
        item.setItemStack(leftover.values().iterator().next());
        return false;
    }

    @EventHandler(ignoreCancelled = true)
    public void onMobSpawn(PreCreatureSpawnEvent event) {
        if (event.getReason() != CreatureSpawnEvent.SpawnReason.NATURAL
                || event.getType().getEntityClass() == null
                || !org.bukkit.entity.Monster.class.isAssignableFrom(event.getType().getEntityClass())) {
            return;
        }
        // The nearest player decides for spawns around them.
        Player nearest = null;
        double best = 128 * 128;
        for (Player player : event.getSpawnLocation().getWorld().getPlayers()) {
            double distance = player.getLocation().distanceSquared(event.getSpawnLocation());
            if (player.getGameMode() != org.bukkit.GameMode.SPECTATOR && distance < best) {
                best = distance;
                nearest = player;
            }
        }
        if (nearest != null && !plugin.settings().enabled(nearest.getUniqueId(), Setting.MOB_SPAWNING)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPhantom(PhantomPreSpawnEvent event) {
        if (event.getSpawningEntity() instanceof Player player
                && !plugin.settings().enabled(player.getUniqueId(), Setting.PHANTOM_SPAWNING)) {
            event.setCancelled(true);
        }
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player != null) {
            plugin.menus().open(player, new HubMenu(player));
        }
        return true;
    }
}
