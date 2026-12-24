package dev.smpcore.menu;

import dev.smpcore.util.Items;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** A yes or no question, asked with single clicks so it works on every client. */
public final class ConfirmMenu extends Menu {

    public ConfirmMenu(String title, ItemStack about, String confirmLabel, Runnable confirm, Runnable cancel) {
        super(3, Text.mm(title));
        button(11, Items.icon(Material.RED_STAINED_GLASS_PANE, "<red><bold>Cancel"), click -> cancel.run());
        button(13, about, null);
        button(15, Items.icon(Material.LIME_STAINED_GLASS_PANE, confirmLabel), click -> confirm.run());
    }
}
