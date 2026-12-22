package dev.smpcore.item;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.OptionalLong;

/** The persistent data that identifies timed shard items. Expiry is wall-clock epoch milliseconds. */
public final class ShardTags {

    public static final NamespacedKey ID = new NamespacedKey("smpcore", "shard_item");
    public static final NamespacedKey EXPIRES_AT = new NamespacedKey("smpcore", "shard_expires");

    private ShardTags() {
    }

    public static boolean isShardItem(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getPersistentDataContainer().has(ID);
    }

    public static OptionalLong expiresAt(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return OptionalLong.empty();
        }
        Long value = stack.getPersistentDataContainer().get(EXPIRES_AT, PersistentDataType.LONG);
        return value == null ? OptionalLong.empty() : OptionalLong.of(value);
    }

    public static boolean isExpired(ItemStack stack) {
        OptionalLong expiry = expiresAt(stack);
        return expiry.isPresent() && expiry.getAsLong() <= System.currentTimeMillis();
    }
}
