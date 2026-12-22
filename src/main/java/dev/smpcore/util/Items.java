package dev.smpcore.util;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemLore;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Item construction and inspection. */
public final class Items {

    /** Marks items that only exist inside plugin menus. */
    private static final NamespacedKey MENU_ICON = new NamespacedKey("smpcore", "menu_icon");

    private Items() {
    }

    public static Component line(String miniMessage) {
        return Text.mm(miniMessage).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static ItemStack icon(Material material, String name, String... lore) {
        return icon(ItemStack.of(material), line(name), Arrays.stream(lore).map(Items::line).toList());
    }

    /** Turns a copy of the base item into a menu icon, keeping its existing lore above the new lines. */
    public static ItemStack icon(ItemStack base, Component name, List<Component> lore) {
        ItemStack stack = base.clone();
        if (name != null) {
            stack.setData(DataComponentTypes.CUSTOM_NAME, name);
        }
        appendLore(stack, lore);
        stack.editPersistentDataContainer(data -> data.set(MENU_ICON, PersistentDataType.BYTE, (byte) 1));
        return stack;
    }

    public static ItemStack head(UUID owner, String ownerName, Component name, List<Component> lore) {
        ItemStack stack = ItemStack.of(Material.PLAYER_HEAD);
        ResolvableProfile.Builder profile = ResolvableProfile.resolvableProfile().uuid(owner);
        if (ownerName.matches("[A-Za-z0-9_]{1,16}")) {
            profile.name(ownerName);
        }
        stack.setData(DataComponentTypes.PROFILE, profile.build());
        return icon(stack, name, lore);
    }

    public static void appendLore(ItemStack stack, List<Component> lines) {
        if (lines.isEmpty()) {
            return;
        }
        ItemLore existing = stack.getData(DataComponentTypes.LORE);
        List<Component> combined = new ArrayList<>(existing == null ? List.of() : existing.lines());
        combined.addAll(lines);
        stack.setData(DataComponentTypes.LORE, ItemLore.lore(combined.subList(0, Math.min(combined.size(), 256))));
    }

    public static boolean isMenuIcon(ItemStack stack) {
        return stack.getPersistentDataContainer().has(MENU_ICON);
    }

    public static boolean isEmpty(ItemStack stack) {
        return stack == null || stack.isEmpty();
    }

    /**
     * Whether the stack is indistinguishable from a freshly created one: no damage, name, enchantments,
     * contents or plugin data. Only such items are bought by material.
     */
    public static boolean isPlain(ItemStack stack) {
        return !isEmpty(stack) && stack.isSimilar(ItemStack.of(stack.getType()));
    }

    /** Splits an amount into full stacks of a plain item. */
    public static List<ItemStack> stacks(Material material, long amount) {
        List<ItemStack> result = new ArrayList<>();
        int size = material.getMaxStackSize();
        for (long left = amount; left > 0; left -= size) {
            result.add(ItemStack.of(material, (int) Math.min(size, left)));
        }
        return result;
    }

    /** {@code netherite_ingot} becomes {@code Netherite Ingot}. */
    public static String displayName(Material material) {
        StringBuilder result = new StringBuilder();
        for (String word : material.name().split("_")) {
            if (!result.isEmpty()) {
                result.append(' ');
            }
            result.append(word.charAt(0)).append(word.substring(1).toLowerCase(java.util.Locale.ROOT));
        }
        return result.toString();
    }
}
