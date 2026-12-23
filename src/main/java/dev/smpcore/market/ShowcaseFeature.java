package dev.smpcore.market;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.database.DatabaseManager;
import dev.smpcore.setting.Setting;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** /worth and /share. */
public final class ShowcaseFeature extends BaseCommand implements Module {

    private final Map<UUID, Long> itemCooldowns = new HashMap<>();
    private final Map<UUID, Long> shopCooldowns = new HashMap<>();

    public ShowcaseFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("worth", "share");
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        return command.equals("worth") ? worth(sender, args) : share(sender, args);
    }

    private boolean worth(CommandSender sender, String[] args) {
        Material material;
        if (args.length == 0) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return true;
            }
            ItemStack held = player.getInventory().getItemInMainHand();
            if (Items.isEmpty(held)) {
                Messages.send(sender, "<red>Hold an item or name a material.");
                return true;
            }
            if (!Items.isPlain(held)) {
                long value = plugin.prices().appraise(held);
                if (value > 0) {
                    Messages.send(sender, "<gray>The server pays <green><value></green> for what you are holding.",
                            Messages.money("value", value));
                } else {
                    Messages.send(sender, "<gray>The server does not buy that.");
                }
                return true;
            }
            material = held.getType();
        } else {
            material = Material.matchMaterial(args[0]);
            if (material == null || !material.isItem()) {
                Messages.send(sender, "<red>Unknown item.");
                return true;
            }
        }
        long price = plugin.prices().sellCents(material);
        int stack = material.getMaxStackSize();
        String name = Items.displayName(material);
        if (price > 0) {
            Messages.send(sender, "<gray><item>: <green><single></green> each, <green><stack></green> per stack of "
                            + stack,
                    Messages.value("item", name), Messages.money("single", price),
                    Messages.money("stack", price * stack));
        } else {
            Messages.send(sender, "<gray>The server does not buy <item>.", Messages.value("item", name));
        }
        Material wanted = material;
        plugin.tasks().then(plugin.database().query(connection -> {
            try (PreparedStatement statement = DatabaseManager.prepare(connection,
                    "SELECT MAX(price_each_cents) FROM buy_orders WHERE status = 'ACTIVE' AND material = ?",
                    wanted.name());
                 ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getLong(1) : 0L;
            }
        }), best -> {
            if (best > price) {
                Messages.send(sender, "<aqua>A buy order pays <best> each.", Messages.money("best", best));
            }
        });
        return true;
    }

    private boolean share(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        String mode = args.length == 0 ? "hand" : args[0].toLowerCase(Locale.ROOT);
        if (mode.equals("shop")) {
            if (ready(player, shopCooldowns, "share.shop-cooldown-seconds", 120)) {
                broadcast(player, Text.mm("<gold><name></gold> <gray>invites you to the server shop! "
                                + "<click:run_command:'/shop'><hover:show_text:'Open /shop'><green><bold>[Open Shop]",
                        Messages.value("name", player.getName())));
            }
            return true;
        }
        if (!mode.equals("hand")) {
            return false;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (Items.isEmpty(held)) {
            Messages.send(player, "<red>Hold the item you want to show.");
            return true;
        }
        if (ready(player, itemCooldowns, "share.item-cooldown-seconds", 15)) {
            broadcast(player, Text.mm("<gold><name></gold> <gray>is showing off <white><amount>x </white><item>",
                    Messages.value("name", player.getName()),
                    Messages.value("amount", Integer.toString(held.getAmount())),
                    Messages.component("item", held.displayName())));
        }
        return true;
    }

    private boolean ready(Player player, Map<UUID, Long> cooldowns, String path, int fallback) {
        long now = System.currentTimeMillis();
        long until = cooldowns.getOrDefault(player.getUniqueId(), 0L);
        if (until > now) {
            Messages.send(player, "<red>Wait " + Formats.duration((until - now + 999) / 1000) + " before sharing again.");
            return false;
        }
        cooldowns.put(player.getUniqueId(), now + plugin.configs().main().getLong(path, fallback) * 1000);
        return true;
    }

    private void broadcast(Player sender, Component message) {
        for (Player viewer : plugin.getServer().getOnlinePlayers()) {
            boolean wanted = viewer.equals(sender)
                    || plugin.settings().enabled(viewer.getUniqueId(), Setting.SHARE_BROADCASTS)
                    && !plugin.social().isIgnoring(viewer.getUniqueId(), sender.getUniqueId());
            if (wanted) {
                viewer.sendMessage(message);
            }
        }
        plugin.getServer().getConsoleSender().sendMessage(message);
    }

    @Override
    protected List<String> suggest(CommandSender sender, String command, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        if (command.equals("share")) {
            return List.of("hand", "shop");
        }
        return Arrays.stream(Material.values())
                .filter(material -> plugin.prices().sellCents(material) > 0)
                .map(material -> material.name().toLowerCase(Locale.ROOT))
                .toList();
    }
}
