package dev.smpcore.market;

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

    private record Category(String displayName, String title, Material icon, int slot, List<Material> items) {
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
            List<Material> items = new ArrayList<>();
            for (String name : category.getStringList("items")) {
                Material material = Material.matchMaterial(name);
                if (material == null || !material.isItem() || plugin.prices().buyCents(material) <= 0) {
                    plugin.getLogger().warning("shop.yml: " + name + " is not an item with a buy price.");
                } else {
                    items.add(material);
                }
            }
            Material icon = Material.matchMaterial(category.getString("icon", "CHEST"));
            categories.add(new Category(category.getString("display-name", key),
                    category.getString("title", title), icon == null || !icon.isItem() ? Material.CHEST : icon,
                    category.getInt("slot", categories.size()), items));
        }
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
            for (Category category : categories) {
                button(category.slot(), Items.icon(category.icon(), category.displayName(), "<gray>Click to browse"),
                        click -> plugin.menus().open(player, new CategoryMenu(player, category, 0)));
            }
        }
    }

    private final class CategoryMenu extends Menu {

        CategoryMenu(Player player, Category category, int page) {
            super(6, Text.mm(category.title()));
            int start = page * PER_PAGE;
            for (int i = start; i < Math.min(start + PER_PAGE, category.items().size()); i++) {
                Material material = category.items().get(i);
                long price = plugin.prices().buyCents(material);
                button(i - start, Items.icon(ItemStack.of(material), null, List.of(
                        Items.line("<gray>Buy: <green>" + Formats.money(price)),
                        Items.line("<gray>64x: <green>" + Formats.money(price * 64)),
                        Items.line("<yellow>Left-click <gray>to buy 1"),
                        Items.line("<yellow>Shift-left-click <gray>to buy 64"))),
                        click -> choose(player, material, click));
            }
            pageButtons(page, start + PER_PAGE < category.items().size(),
                    next -> plugin.menus().open(player, new CategoryMenu(player, category, next)));
            button(49, Items.icon(Material.BARRIER, "<red>Back"),
                    click -> plugin.menus().open(player, new MainMenu(player)));
        }
    }

    private void choose(Player player, Material material, ClickType click) {
        switch (click) {
            case LEFT -> buy(player, material, 1);
            case SHIFT_LEFT -> buy(player, material, 64);
            case RIGHT, SHIFT_RIGHT -> Messages.send(player,
                    "<red>The shop only sells to you. Use <click:run_command:'/sell'><yellow>/sell</click> to sell.");
            default -> {
                // Number keys, drops and double clicks do nothing.
            }
        }
    }

    private void buy(Player player, Material material, int amount) {
        if (!fits(player, material, amount)) {
            Messages.send(player, "<red>You do not have room for that.");
            return;
        }
        UUID id = player.getUniqueId();
        if (!plugin.actionLock().acquire(id)) {
            return;
        }
        long cost = plugin.prices().buyCents(material) * amount;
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
