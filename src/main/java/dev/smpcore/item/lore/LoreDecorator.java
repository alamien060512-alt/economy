package dev.smpcore.item.lore;

import dev.smpcore.economy.PriceService;
import dev.smpcore.item.ShardTags;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemLore;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * Adds display-only lore to a copy of an item, and removes it again. Every added line carries a marker
 * so that lines a client sends back can be recognised. Safe to call from the network thread.
 */
final class LoreDecorator {

    private static final String MARKER = "smpcore:display";
    private final PriceService prices;

    LoreDecorator(PriceService prices) {
        this.prices = prices;
    }

    /** Returns a decorated copy, or null if the item needs no extra lore. */
    ItemStack decorate(ItemStack original, boolean showWorth) {
        if (Items.isEmpty(original)) {
            return null;
        }
        List<Component> lines = new ArrayList<>(2);
        OptionalLong expiry = ShardTags.expiresAt(original);
        if (expiry.isPresent()) {
            long seconds = Math.max(0, (expiry.getAsLong() - System.currentTimeMillis()) / 1000);
            lines.add(mark("<gray>Expires in: <red>" + Formats.duration(seconds)));
        }
        if (showWorth && !Items.isMenuIcon(original)) {
            long sell = prices.sellCents(original.getType());
            if (sell > 0 && Items.isPlain(original)) {
                int stack = original.getMaxStackSize();
                String line = "<gray>Sell Value: <green>" + Formats.money(sell);
                if (stack > 1) {
                    line += " <dark_gray>(Stack: " + Formats.money(sell * stack) + ")";
                }
                lines.add(mark(line));
            }
        }
        if (lines.isEmpty()) {
            return null;
        }
        ItemStack copy = original.clone();
        Items.appendLore(copy, lines);
        return copy;
    }

    /** Returns a copy without injected lines, or null if there were none. */
    ItemStack strip(ItemStack original) {
        if (Items.isEmpty(original)) {
            return null;
        }
        ItemLore lore = original.getData(DataComponentTypes.LORE);
        if (lore == null) {
            return null;
        }
        List<Component> kept = lore.lines().stream().filter(line -> !MARKER.equals(line.insertion())).toList();
        if (kept.size() == lore.lines().size()) {
            return null;
        }
        ItemStack copy = original.clone();
        if (kept.isEmpty()) {
            copy.resetData(DataComponentTypes.LORE);
        } else {
            copy.setData(DataComponentTypes.LORE, ItemLore.lore(kept));
        }
        return copy;
    }

    private static Component mark(String line) {
        return Items.line(line).insertion(MARKER);
    }
}
