package dev.smpcore.spawner;

import dev.smpcore.util.Items;
import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/** The spawner item, carrying its type in persistent data. Equal types stack. */
public final class SpawnerItems {

    private static final NamespacedKey TYPE = new NamespacedKey("smpcore", "spawner_type");

    private SpawnerItems() {
    }

    public static ItemStack create(SpawnerType type, int amount) {
        ItemStack stack = ItemStack.of(Material.SPAWNER, amount);
        stack.setData(DataComponentTypes.CUSTOM_NAME, Items.line("<yellow>" + type.displayName()));
        stack.editPersistentDataContainer(data -> data.set(TYPE, PersistentDataType.STRING, type.id()));
        return stack;
    }

    /** The type id of a spawner item, or null for anything else. */
    public static String typeId(ItemStack stack) {
        if (stack == null || stack.getType() != Material.SPAWNER) {
            return null;
        }
        return stack.getPersistentDataContainer().get(TYPE, PersistentDataType.STRING);
    }
}
