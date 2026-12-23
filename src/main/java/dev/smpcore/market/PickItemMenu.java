package dev.smpcore.market;

import dev.smpcore.menu.Menu;
import dev.smpcore.util.Items;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.event.inventory.InventoryClickEvent;

import java.util.function.IntConsumer;

/** Asks the player to click one of their own items. Nothing leaves the inventory here. */
final class PickItemMenu extends Menu {

    private final IntConsumer picked;

    PickItemMenu(String title, IntConsumer picked, Runnable back) {
        super(1, Text.mm(title));
        this.picked = picked;
        button(4, Items.icon(Material.HOPPER, "<yellow>Click an item in your inventory"), null);
        button(0, Items.icon(Material.ARROW, "<red>Back"), click -> back.run());
    }

    @Override
    public void click(InventoryClickEvent event) {
        super.click(event);
        if (event.getClickedInventory() == event.getView().getBottomInventory()
                && !Items.isEmpty(event.getCurrentItem())) {
            picked.accept(event.getSlot());
        }
    }
}
