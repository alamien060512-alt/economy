package dev.smpcore.shardshop;

import net.kyori.adventure.text.Component;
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
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** /shardshop: keys, spawners and timed gear for shards. */
public final class ShardShopFeature extends BaseCommand implements Module {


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

    /** One thing for sale, read from a shardshop.yml entry. */
    private record Offer(ItemStack icon, String name, long price, int max, java.util.function.IntConsumer buy,
                         Crate crate) {
    }

    private record Section(String name, Material icon, List<Offer> offers) {
    }

    private List<Section> sections(Player player) {
        List<Section> result = new ArrayList<>();
        ConfigurationSection sections = plugin.configs().get(ConfigFile.SHARD_SHOP)
                .getConfigurationSection("sections");
        if (sections == null) {
            return result;
        }
        for (String key : sections.getKeys(false)) {
            ConfigurationSection entries = sections.getConfigurationSection(key + ".entries");
            if (entries == null) {
                continue;
            }
            List<Offer> offers = new ArrayList<>();
            for (String name : entries.getKeys(false)) {
                ConfigurationSection entry = entries.getConfigurationSection(name);
                if (entry == null || entry.getLong("price") <= 0) {
                    plugin.getLogger().warning("shardshop.yml: " + name + " needs a positive price.");
                    continue;
                }
                Offer offer = offer(player, entry);
                if (offer != null) {
                    offers.add(offer);
                }
            }
            result.add(new Section(sections.getString(key + ".header.name", key),
                    material(sections.getString(key + ".header.icon")), offers));
        }
        return result;
    }

    private Offer offer(Player player, ConfigurationSection entry) {
        long price = entry.getLong("price");
        Material icon = material(entry.getString("icon"));
        if (entry.isString("crate")) {
            Crate crate = plugin.crates().crate(entry.getString("crate"));
            if (crate == null) {
                return null;
            }
            String name = entry.getString("name", crate.displayName());
            return new Offer(ItemStack.of(icon), name, price, 64,
                    amount -> buyKeys(player, crate, price * amount, amount), crate);
        }
        if (entry.isString("type")) {
            String type = entry.getString("type");
            if (plugin.spawners().createItem(type, 1) == null) {
                return null;
            }
            String typeName = plugin.spawners().type(type).displayName();
            return new Offer(ItemStack.of(icon), "<yellow>" + typeName, price, 64,
                    amount -> buyItems(player, amount + "x " + typeName, price * amount,
                            List.of(plugin.spawners().createItem(type, amount))), null);
        }
        ShardItemType item = ShardItemType.byId(entry.getString("item", ""));
        if (item == null) {
            return null;
        }
        // Created at purchase, so its timer starts now.
        return new Offer(ItemStack.of(icon), entry.getString("name", item.displayName()), price, 1,
                amount -> buyItems(player, item.name().toLowerCase(Locale.ROOT), price,
                        List.of(plugin.shardItems().create(item))), null);
    }

    private static String cost(long shards) {
        return "<gray>Price: <light_purple>" + Formats.number(shards) + " shards";
    }

    private Component title() {
        return Text.mm(plugin.configs().get(ConfigFile.SHARD_SHOP).getString("title", "<dark_gray>Shard Shop"));
    }

    /** Fills every empty slot so the choices stand out. */
    private static ItemStack filler() {
        return Items.icon(Material.BLACK_STAINED_GLASS_PANE, " ");
    }

    private final class ShopMenu extends Menu {

        ShopMenu(Player player) {
            super(3, title());
            for (int slot = 0; slot < 27; slot++) {
                button(slot, filler(), null);
            }
            List<Section> sections = sections(player);
            int count = Math.min(sections.size(), 4);
            for (int i = 0; i < count; i++) {
                Section section = sections.get(i);
                int index = i;
                button(13 - (count - 1) + i * 2, Items.icon(section.icon(), section.name(),
                                "<gray>" + section.offers().size() + " offers", "<yellow>Click to browse"),
                        click -> plugin.menus().open(player, new SectionMenu(player, index)));
            }
            button(22, Items.icon(Material.AMETHYST_SHARD, "<light_purple>Your shards: <white>" + Formats.number(
                    plugin.economy().cached(player.getUniqueId()).shards()),
                    "<gray>Earn more in the AFK zone: <white>/afk"), null);
        }
    }

    private final class SectionMenu extends Menu {

        SectionMenu(Player player, int index) {
            super(3, title());
            for (int slot = 0; slot < 27; slot++) {
                button(slot, filler(), null);
            }
            List<Offer> offers = sections(player).get(index).offers();
            int count = Math.min(offers.size(), 9);
            for (int i = 0; i < count; i++) {
                Offer offer = offers.get(i);
                button(9 + (9 - count) / 2 + i, Items.icon(offer.icon(), Items.line(offer.name()), List.of(
                                Items.line(cost(offer.price())), Items.line("<yellow>Click to buy"))),
                        click -> plugin.menus().open(player, new BuyMenu(player, index, offer)));
            }
            button(22, Items.icon(Material.ARROW, "<gray>Back"),
                    click -> plugin.menus().open(player, new ShopMenu(player)));
        }
    }

    /** Picks an amount where more than one makes sense, then confirms. */
    private final class BuyMenu extends Menu {

        private final Player player;
        private final int section;
        private final Offer offer;
        private int amount = 1;

        BuyMenu(Player player, int section, Offer offer) {
            super(3, title());
            this.player = player;
            this.section = section;
            this.offer = offer;
            render();
        }

        private void render() {
            clear();
            long total = offer.price() * amount;
            button(13, Items.icon(offer.icon().asQuantity(Math.min(amount, offer.icon().getMaxStackSize())),
                    Items.line(offer.name()), List.of(Items.line("<gray>Amount: <white>" + amount),
                            Items.line(cost(total)))), null);
            if (offer.max() > 1) {
                adjust(10, false, "-10", amount - 10, amount > 10);
                adjust(11, false, "-1", amount - 1, amount > 1);
                adjust(15, true, "+1", amount + 1, amount < offer.max());
                adjust(16, true, "+10", amount == 1 ? 10 : amount + 10, amount < offer.max());
            }
            button(21, Items.icon(Material.RED_STAINED_GLASS, "<red>Back"),
                    click -> plugin.menus().open(player, new SectionMenu(player, section)));
            button(23, Items.icon(Material.LIME_STAINED_GLASS, "<green>Confirm",
                    "<gray>Pay <light_purple>" + Formats.number(total) + " shards"), click -> {
                player.closeInventory();
                offer.buy().accept(amount);
            });
            if (offer.crate() != null) {
                button(4, Items.icon(Material.BOOK, "<yellow>See rewards"),
                        click -> plugin.crates().openPreview(player, offer.crate()));
            }
        }

        private void adjust(int slot, boolean up, String label, int target, boolean shown) {
            if (shown) {
                button(slot, Items.icon(up ? Material.LIME_STAINED_GLASS_PANE : Material.RED_STAINED_GLASS_PANE,
                        (up ? "<green>" : "<red>") + label), click -> {
                    amount = Math.clamp(target, 1, offer.max());
                    render();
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
