package dev.smpcore.item.shard;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.item.ShardTags;
import dev.smpcore.util.Items;
import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Creates shard items. Their clock starts at creation and runs on wall time. */
public final class ShardItems {

    private static final DateTimeFormatter END_FORMAT =
            DateTimeFormatter.ofPattern("d MMM HH:mm z", Locale.US).withZone(ZoneId.systemDefault());

    private final SMPCorePlugin plugin;

    public ShardItems(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    public ItemStack create(ShardItemType type) {
        long hours = Math.max(1, plugin.configs().get(ConfigFile.SHARD_SHOP)
                .getLong("item-durations-hours." + type.id(), type.defaultHours()));
        long expiresAt = System.currentTimeMillis() + hours * 3_600_000L;

        ItemStack item = ItemStack.of(type.material());
        item.setData(DataComponentTypes.CUSTOM_NAME, Items.line(type.displayName()));
        // The live countdown is added by the packet lore; this fixed line also works without it.
        Items.appendLore(item, List.of(
                Items.line("<gray>" + type.description()),
                Items.line("<dark_gray>Vanishes " + END_FORMAT.format(Instant.ofEpochMilli(expiresAt)))));
        item.setData(DataComponentTypes.UNBREAKABLE);
        item.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
        if (type == ShardItemType.PICKAXE || type == ShardItemType.SHOVEL || type == ShardItemType.AXE) {
            item.addUnsafeEnchantment(Enchantment.EFFICIENCY, 5);
        }
        item.editPersistentDataContainer(data -> {
            data.set(ShardTags.ID, PersistentDataType.STRING, type.id());
            data.set(ShardTags.EXPIRES_AT, PersistentDataType.LONG, expiresAt);
        });
        return item;
    }

    /** The type of a shard item, or null for any other item. */
    public static ShardItemType typeOf(ItemStack item) {
        if (!ShardTags.isShardItem(item)) {
            return null;
        }
        return ShardItemType.byId(item.getPersistentDataContainer().get(ShardTags.ID, PersistentDataType.STRING));
    }
}
