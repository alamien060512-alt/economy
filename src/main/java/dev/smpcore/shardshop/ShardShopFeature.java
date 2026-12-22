package dev.smpcore.shardshop;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.crate.Crate;
import dev.smpcore.crate.CrateKeys;
import dev.smpcore.economy.DeliveryService;
import dev.smpcore.item.shard.ShardItemType;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** /shardshop: keys, spawners and timed gear for shards. */
public final class ShardShopFeature extends BaseCommand implements Module {

    private static final int BULK = 5;

    public ShardShopFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("shardshop");
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player != null) {
            plugin.menus().open(player, new ShopMenu(player));
        }
        return true;
    }

    private final class ShopMenu extends Menu {

        private final Player player;

        ShopMenu(Player player) {
            super(plugin.configs().get(ConfigFile.SHARD_SHOP).getInt("rows", 6),
                    Text.mm(plugin.configs().get(ConfigFile.SHARD_SHOP).getString("title", "<dark_gray>Shard Shop")));
            this.player = player;
            ConfigurationSection sections = plugin.configs().get(ConfigFile.SHARD_SHOP)
                    .getConfigurationSection("sections");
            if (sections == null) {
                return;
            }
            for (String key : sections.getKeys(false)) {
                ConfigurationSection header = sections.getConfigurationSection(key + ".header");
                if (header != null) {
                    button(header.getInt("slot"), Items.icon(material(header.getString("icon")),
                            header.getString("name", key)), null);
                }
                ConfigurationSection entries = sections.getConfigurationSection(key + ".entries");
                if (entries == null) {
                    continue;
                }
                for (String name : entries.getKeys(false)) {
                    ConfigurationSection entry = entries.getConfigurationSection(name);
                    if (entry != null && entry.getLong("price") > 0) {
                        add(entry);
                    } else {
                        plugin.getLogger().warning("shardshop.yml: " + name + " needs a positive price.");
                    }
                }
            }
        }

        private void add(ConfigurationSection entry) {
            long price = entry.getLong("price");
            int slot = entry.getInt("slot");
            Material icon = material(entry.getString("icon"));
            String cost = "<gray>Price: <light_purple>" + Formats.number(price) + " shards";

            if (entry.isString("crate")) {
                Crate crate = plugin.crates().crate(entry.getString("crate"));
                if (crate == null) {
                    return;
                }
                button(slot, Items.icon(icon, entry.getString("name", crate.displayName()), cost,
                        "<yellow>Left-click <gray>to buy 1",
                        "<yellow>Shift-left-click <gray>to buy " + BULK,
                        "<yellow>Right-click <gray>to see rewards"), click -> {
                            if (click == ClickType.LEFT) {
                                buyKeys(player, crate, price, 1);
                            } else if (click == ClickType.SHIFT_LEFT) {
                                buyKeys(player, crate, price * BULK, BULK);
                            } else if (click == ClickType.RIGHT) {
                                plugin.crates().openPreview(player, crate);
                            }
                        });
            } else if (entry.isString("type")) {
                String type = entry.getString("type");
                ItemStack sample = plugin.spawners().createItem(type, 1);
                if (sample == null) {
                    return;
                }
                String typeName = plugin.spawners().type(type).displayName();
                button(slot, Items.icon(icon, "<yellow>" + typeName, cost,
                        "<yellow>Left-click <gray>to buy 1",
                        "<yellow>Shift-left-click <gray>to buy " + BULK), click -> {
                            if (click == ClickType.LEFT) {
                                buyItems(player, typeName, price, List.of(sample));
                            } else if (click == ClickType.SHIFT_LEFT) {
                                buyItems(player, BULK + "x " + typeName, price * BULK,
                                        List.of(plugin.spawners().createItem(type, BULK)));
                            }
                        });
            } else {
                ShardItemType item = ShardItemType.byId(entry.getString("item", ""));
                if (item == null) {
                    return;
                }
                button(slot, Items.icon(icon, entry.getString("name", item.displayName()), cost,
                        "<gray>" + item.description(), "<yellow>Left-click <gray>to buy"), click -> {
                            if (click == ClickType.LEFT) {
                                // Created at purchase, so its timer starts now.
                                buyItems(player, item.name().toLowerCase(Locale.ROOT), price,
                                        List.of(plugin.shardItems().create(item)));
                            }
                        });
            }
        }
    }

    private static Material material(String name) {
        Material material = name == null ? null : Material.matchMaterial(name);
        return material != null && material.isItem() ? material : Material.PAPER;
    }

    private void buyKeys(Player player, Crate crate, long cost, long amount) {
        UUID id = player.getUniqueId();
        purchase(player, amount + "x " + crate.id() + " key", cost, plugin.economy().execute(ledger -> {
            ledger.takeShards(id, cost);
            CrateKeys.add(ledger.connection(), id, crate.id(), amount);
            return null;
        }));
    }

    private void buyItems(Player player, String what, long cost, List<ItemStack> items) {
        UUID id = player.getUniqueId();
        List<byte[]> data = new ArrayList<>();
        items.forEach(item -> data.add(item.serializeAsBytes()));
        purchase(player, what, cost, plugin.economy().execute(ledger -> {
            ledger.takeShards(id, cost);
            DeliveryService.queue(ledger.connection(), id, data);
            return null;
        }));
    }

    private void purchase(Player player, String what, long cost,
                          java.util.concurrent.CompletableFuture<Object> transaction) {
        plugin.tasks().then(transaction, ignored -> {
            plugin.placeholders().reload(player.getUniqueId());
            plugin.delivery().collect(player, false);
            Messages.send(player, "<gray>Bought <white><what></white> for <light_purple>" + Formats.number(cost)
                    + " shards", Placeholder.unparsed("what", what));
            plugin.social().announcePurchase(player, Text.mm("<gray><name> bought <what> from the shard shop.",
                    Placeholder.unparsed("name", player.getName()), Placeholder.unparsed("what", what)));
        }, failure -> Messages.error(player, failure));
    }
}
