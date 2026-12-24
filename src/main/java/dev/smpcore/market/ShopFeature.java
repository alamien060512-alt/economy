package dev.smpcore.market;

import dev.smpcore.util.Bedrock;
import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.economy.Stat;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** /shop: the buy-only server shop laid out by shop.yml. */
public final class ShopFeature extends BaseCommand implements Module {

    private static final int PER_PAGE = 45;
    /** Most of an unstackable item in one purchase. */
    private static final int MAX_UNSTACKABLE = 36;

    private record Offer(Material material, long cents) {
    }

    private record Category(String displayName, String title, Material icon, int slot, List<Offer> items) {
    }

    private final List<Category> categories = new ArrayList<>();
    private String title;
    private int rows;

    public ShopFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        load();
        register("shop");
    }

    private void load() {
        ConfigurationSection config = plugin.configs().get(ConfigFile.SHOP);
        title = config.getString("title", "<dark_gray>Server Shop");
        rows = config.getInt("rows", 3);
        categories.clear();
        ConfigurationSection section = config.getConfigurationSection("categories");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            ConfigurationSection category = section.getConfigurationSection(key);
            if (category == null) {
                continue;
            }
            List<Offer> items = new ArrayList<>();
            for (Object entry : category.getList("items", List.of())) {
                Offer offer = offer(entry);
                if (offer != null) {
                    items.add(offer);
                }
            }
            Material icon = Material.matchMaterial(category.getString("icon", "CHEST"));
            categories.add(new Category(category.getString("display-name", key),
                    category.getString("title", title), icon == null || !icon.isItem() ? Material.CHEST : icon,
                    category.getInt("slot", categories.size()), items));
        }
    }

    /** Reads {@code MATERIAL} or {@code {material: MATERIAL, price: 1}}, or null if it cannot be sold safely. */
    private Offer offer(Object entry) {
        String name = entry instanceof java.util.Map<?, ?> map ? String.valueOf(map.get("material"))
                : String.valueOf(entry);
        Material material = Material.matchMaterial(name);
        if (material == null || !material.isItem()) {
            plugin.getLogger().warning("shop.yml: " + name + " is not an item.");
            return null;
        }
        long cents = entry instanceof java.util.Map<?, ?> map && map.get("price") instanceof Number price
                ? Formats.toCents(price.doubleValue()) : plugin.prices().buyCents(material);
        if (cents <= 0 || cents <= plugin.prices().sellCents(material)) {
            plugin.getLogger().warning("shop.yml: " + name + " needs a price above its sell-price; skipped.");
            return null;
        }
        return new Offer(material, cents);
    }

    /** The price right now, with any seasonal discount but never low enough to resell at a profit. */
    private long price(Offer offer) {
        if (!plugin.seasons().active()) {
            return offer.cents();
        }
        long discounted = Math.round(offer.cents() * (1 - plugin.seasons().shopDiscount() / 100));
        return Math.max(discounted, (long) (plugin.prices().sellCents(offer.material()) * 1.05) + 1);
    }

    private Category seasonal() {
        List<Offer> offers = new ArrayList<>();
        for (Object entry : plugin.seasons().shopItems()) {
            Offer offer = offer(entry);
            if (offer != null) {
                offers.add(offer);
            }
        }
        return offers.isEmpty() ? null : new Category(plugin.seasons().displayName(), "<dark_gray>Seasonal Shop",
                plugin.seasons().icon(), 22, offers);
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player != null) {
            plugin.menus().open(player, new MainMenu(player));
        }
        return true;
    }

    private final class MainMenu extends Menu {

        MainMenu(Player player) {
            super(rows, Text.mm(title));
            Category seasonal = seasonal();
            if (seasonal != null) {
                button(seasonal.slot(), Items.icon(seasonal.icon(), seasonal.displayName(),
                                "<gold>Limited seasonal items", "<gray>Click to browse"),
                        click -> plugin.menus().open(player, new CategoryMenu(player, seasonal, 0)));
            }
            for (Category category : categories) {
                button(category.slot(), Items.icon(category.icon(), category.displayName(), "<gray>Click to browse"),
                        click -> plugin.menus().open(player, new CategoryMenu(player, category, 0)));
            }
            ConfigurationSection shards =
                    plugin.configs().get(ConfigFile.SHOP).getConfigurationSection("shard-shop-button");
            if (shards != null) {
                Material icon = Material.matchMaterial(shards.getString("icon", "AMETHYST_SHARD"));
                button(shards.getInt("slot", 15), Items.icon(icon == null ? Material.AMETHYST_SHARD : icon,
                        shards.getString("name", "<light_purple>Shard Shop"), "<gray>Click to browse"), click -> {
                    player.closeInventory();
                    player.performCommand("shardshop");
                });
            }
        }
    }

    /** Small categories sit centred in three rows; larger ones use paged six-row menus. */
    private final class CategoryMenu extends Menu {

        CategoryMenu(Player player, Category category, int page) {
            super(category.items().size() <= 9 ? 3 : 6, Text.mm(category.title()));
            int size = category.items().size();
            boolean compact = size <= 9;
            int start = page * PER_PAGE;
            int first = compact ? 9 + (9 - size) / 2 : 0;
            for (int i = start; i < Math.min(start + PER_PAGE, size); i++) {
                Offer offer = category.items().get(i);
                button(first + i - start, Items.icon(ItemStack.of(offer.material()), null, List.of(
                        Items.line("<gray>Buy Price: <green>" + Formats.money(price(offer))),
                        Items.line("<yellow>Click to buy"))),
                        click -> choose(player, category, offer, click));
            }
            pageButtons(page, start + PER_PAGE < size,
                    next -> plugin.menus().open(player, new CategoryMenu(player, category, next)));
            button(inventory.getSize() - (compact ? 9 : 5), Items.icon(Material.RED_STAINED_GLASS_PANE, "<red>Back"),
                    click -> plugin.menus().open(player, new MainMenu(player)));
        }
    }

    /** Picks an amount, then confirms. */
    private final class BuyMenu extends Menu {

        private final Player player;
        private final Category category;
        private final Offer offer;
        private final int max;
        private int amount = 1;

        BuyMenu(Player player, Category category, Offer offer) {
            super(3, Text.mm("<dark_gray>Buying " + Items.displayName(offer.material())));
            this.player = player;
            this.category = category;
            this.offer = offer;
            int stack = offer.material().getMaxStackSize();
            this.max = stack == 1 ? MAX_UNSTACKABLE : stack;
            render();
        }

        private void render() {
            clear();
            ItemStack shown = ItemStack.of(offer.material(), Math.min(amount, offer.material().getMaxStackSize()));
            button(13, Items.icon(shown, null, List.of(
                    Items.line("<gray>Amount: <white>" + amount),
                    Items.line("<gray>Total: <green>" + Formats.money(price(offer) * amount)))), null);
            // Set to 1, remove 10, remove 1 on the left; add 1, add 10, set to the maximum on the right.
            adjust(9, Material.RED_STAINED_GLASS_PANE, "<red>Set to 1", 1, amount > 1);
            adjust(10, Material.RED_STAINED_GLASS_PANE, "<red>-10", amount - 10, amount > 10);
            adjust(11, Material.RED_STAINED_GLASS_PANE, "<red>-1", amount - 1, amount > 1);
            adjust(15, Material.LIME_STAINED_GLASS_PANE, "<green>+1", amount + 1, amount < max);
            adjust(16, Material.LIME_STAINED_GLASS_PANE, "<green>+10", amount == 1 ? 10 : amount + 10,
                    amount < max && max >= 10);
            adjust(17, Material.LIME_STAINED_GLASS_PANE, "<green>Set to " + max, max, amount < max);
            button(21, Items.icon(Material.RED_STAINED_GLASS, "<red>Cancel"),
                    click -> plugin.menus().open(player, new CategoryMenu(player, category, 0)));
            button(23, Items.icon(Material.LIME_STAINED_GLASS, "<green>Confirm",
                    "<gray>Pay <green>" + Formats.money(price(offer) * amount)),
                    click -> buy(player, offer, amount));
        }

        private void adjust(int slot, Material icon, String name, int target, boolean shown) {
            if (shown) {
                button(slot, Items.icon(icon, name), click -> {
                    amount = Math.clamp(target, 1, max);
                    render();
                });
            }
        }
    }

    private void choose(Player player, Category category, Offer offer, ClickType click) {
        // Bedrock cannot tell left from right, so every tap opens the buy screen there.
        if (Bedrock.is(player)) {
            plugin.menus().open(player, new BuyMenu(player, category, offer));
            return;
        }
        switch (click) {
            case LEFT, SHIFT_LEFT -> plugin.menus().open(player, new BuyMenu(player, category, offer));
            case RIGHT, SHIFT_RIGHT -> Messages.send(player,
                    "<red>The shop only sells to you. Use <click:run_command:'/sell'><yellow>/sell</click> to sell.");
            default -> {
                // Number keys, drops and double clicks do nothing.
            }
        }
    }

    private void buy(Player player, Offer offer, int amount) {
        Material material = offer.material();
        if (!fits(player, material, amount)) {
            Messages.send(player, "<red>You do not have room for that.");
            return;
        }
        UUID id = player.getUniqueId();
        if (!plugin.actionLock().acquire(id)) {
            return;
        }
        long cost = price(offer) * amount;
        plugin.tasks().then(plugin.economy().execute(ledger -> {
            ledger.withdraw(id, cost);
            ledger.stat(id, Stat.MARKET_PURCHASES, 1);
            return null;
        }), ignored -> {
            plugin.actionLock().release(id);
            plugin.delivery().give(id, Items.stacks(material, amount));
            Messages.send(player, "<gray>Bought <white><amount>x <item></white> for <green><cost>",
                    Messages.value("amount", Integer.toString(amount)),
                    Messages.value("item", Items.displayName(material)), Messages.money("cost", cost));
            plugin.social().announcePurchase(player, Text.mm("<gray><name> bought <amount>x <item> from the shop.",
                    Messages.value("name", player.getName()),
                    Messages.value("amount", Integer.toString(amount)),
                    Messages.value("item", Items.displayName(material))));
        }, failure -> {
            plugin.actionLock().release(id);
            Messages.error(player, failure);
        });
    }

    private static boolean fits(Player player, Material material, int amount) {
        ItemStack sample = ItemStack.of(material);
        int room = 0;
        for (ItemStack slot : player.getInventory().getStorageContents()) {
            if (Items.isEmpty(slot)) {
                room += sample.getMaxStackSize();
            } else if (slot.isSimilar(sample)) {
                room += Math.max(0, slot.getMaxStackSize() - slot.getAmount());
            }
        }
        return room >= amount;
    }
}
