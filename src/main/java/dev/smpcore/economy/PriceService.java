package dev.smpcore.economy;

import dev.smpcore.item.ShardTags;
import dev.smpcore.item.shard.ShardItemType;
import dev.smpcore.item.shard.ShardItems;
import dev.smpcore.spawner.SpawnerItems;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What the server charges and pays. Built once at startup and never changed, so it may be read from
 * any thread. Zero means the server does not trade the item that way.
 */
public final class PriceService {

    /** The most one shard item or spawner can ever sell for. */
    private static final long SPECIAL_CAP_CENTS = 50_000L * 100;

    private final Map<Material, Long> buy;
    private final Map<Material, Long> sell;
    private final Map<ShardItemType, Long> shardValues = new EnumMap<>(ShardItemType.class);
    private final Map<ShardItemType, Long> shardLifetimes = new EnumMap<>(ShardItemType.class);
    private final Map<String, Long> spawnerValues = new HashMap<>();
    private final long enchantmentBonus;
    /** A seasonal multiplier on what the server pays. */
    private volatile double sellFactor = 1;

    public PriceService(ConfigurationSection prices, ConfigurationSection values, ConfigurationSection shardShop,
                        Iterator<Recipe> recipes) {
        Map<Material, Long> bought = new EnumMap<>(Material.class);
        Map<Material, Long> listed = new EnumMap<>(Material.class);
        if (prices != null) {
            for (String key : prices.getKeys(false)) {
                Material material = Material.matchMaterial(key);
                if (material != null) {
                    bought.put(material, Math.max(0, Formats.toCents(prices.getDouble(key + ".buy-price", -1))));
                    long cents = Formats.toCents(prices.getDouble(key + ".sell-price", -1));
                    if (cents > 0) {
                        listed.put(material, cents);
                    }
                }
            }
        }
        this.buy = Map.copyOf(bought);
        this.sell = Map.copyOf(sellPrices(listed, values, RecipeCosts.read(recipes)));
        this.enchantmentBonus = Math.max(0, Formats.toCents(values.getDouble("enchantment-level-bonus", 20)));
        for (ShardItemType type : ShardItemType.values()) {
            shardValues.put(type, capped(values.getDouble("shard-items." + type.id(), 0)));
            shardLifetimes.put(type, Math.max(1,
                    shardShop.getLong("item-durations-hours." + type.id(), type.defaultHours())) * 3_600_000L);
        }
        ConfigurationSection spawners = values.getConfigurationSection("spawners");
        if (spawners != null) {
            for (String key : spawners.getKeys(false)) {
                spawnerValues.put(key.toUpperCase(Locale.ROOT), capped(spawners.getDouble(key, 0)));
            }
        }
    }

    private static long capped(double dollars) {
        return Math.clamp(Formats.toCents(dollars), 0, SPECIAL_CAP_CENTS);
    }

    private static Pattern pattern(String name) {
        return Pattern.compile(Pattern.quote(name.toUpperCase(Locale.ROOT)).replace("*", "\\E.*\\Q"));
    }

    private static Map<Material, Long> sellPrices(Map<Material, Long> listed, ConfigurationSection values,
                                                  List<RecipeCosts.Entry> recipes) {
        List<Pattern> unsellable = values.getStringList("unsellable").stream().map(PriceService::pattern).toList();
        Map<Pattern, Long> named = new java.util.LinkedHashMap<>();
        ConfigurationSection section = values.getConfigurationSection("values");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                named.put(pattern(key), Math.max(0, Formats.toCents(section.getDouble(key, 0))));
            }
        }
        long fallback = Math.max(0, Formats.toCents(values.getDouble("default-price", 1)));

        Set<Material> craftable = EnumSet.noneOf(Material.class);
        recipes.forEach(recipe -> craftable.add(recipe.result()));

        Map<Material, Long> known = new EnumMap<>(Material.class);
        Set<Material> fixed = EnumSet.noneOf(Material.class);
        List<Material> traded = new ArrayList<>();
        for (Material material : Material.values()) {
            if (material.name().startsWith("LEGACY_") || !material.isItem() || material.isAir()) {
                continue;
            }
            if (unsellable.stream().anyMatch(entry -> entry.matcher(material.name()).matches())) {
                fixed.add(material);
                continue;
            }
            traded.add(material);
            Long price = listed.get(material);
            if (price == null) {
                price = named.entrySet().stream()
                        .filter(entry -> entry.getKey().matcher(material.name()).matches())
                        .map(Map.Entry::getValue).findFirst().orElse(null);
            }
            if (price != null) {
                known.put(material, price);
                fixed.add(material);
            } else if (!craftable.contains(material)) {
                known.put(material, fallback);
            }
        }

        // Prices only ever fall, so a few passes settle even long crafting chains.
        for (int pass = 0; pass < 32; pass++) {
            boolean changed = false;
            for (RecipeCosts.Entry recipe : recipes) {
                if (fixed.contains(recipe.result())) {
                    continue;
                }
                OptionalLong cost = recipe.costEach(known);
                Long current = known.get(recipe.result());
                if (cost.isPresent() && (current == null || cost.getAsLong() < current)) {
                    known.put(recipe.result(), cost.getAsLong());
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        traded.forEach(material -> known.putIfAbsent(material, fallback));
        known.values().removeIf(price -> price <= 0);
        return known;
    }

    public long buyCents(Material material) {
        return buy.getOrDefault(material, 0L);
    }

    /** The price of one unmodified item. */
    public long sellCents(Material material) {
        return Math.round(sell.getOrDefault(material, 0L) * sellFactor);
    }

    /** Raises every material price by up to a quarter. Shard items and spawners are not affected. */
    public void setSellBonus(double percent) {
        sellFactor = 1 + Math.clamp(percent, 0, 25) / 100;
    }

    /** What the server pays for this whole stack, or 0 if it will not buy it. */
    public long appraise(ItemStack stack) {
        return Items.isEmpty(stack) ? 0 : each(stack, 0) * stack.getAmount();
    }

    private long each(ItemStack stack, int depth) {
        if (Items.isMenuIcon(stack) || ShardTags.isExpired(stack)) {
            return 0;
        }
        ShardItemType shard = ShardItems.typeOf(stack);
        if (shard != null) {
            long left = ShardTags.expiresAt(stack).orElse(0) - System.currentTimeMillis();
            double share = Math.clamp((double) left / shardLifetimes.get(shard), 0, 1);
            return Math.round(shardValues.get(shard) * share);
        }
        String spawner = SpawnerItems.typeId(stack);
        if (spawner != null) {
            return spawnerValues.getOrDefault(spawner.toUpperCase(Locale.ROOT),
                    spawnerValues.getOrDefault("DEFAULT", 0L));
        }
        long value = sellCents(stack.getType());
        if (value <= 0 || Items.isPlain(stack)) {
            return value;
        }
        Integer damage = stack.getData(DataComponentTypes.DAMAGE);
        Integer maxDamage = stack.getData(DataComponentTypes.MAX_DAMAGE);
        if (damage != null && maxDamage != null && maxDamage > 0) {
            value = value * Math.max(0, maxDamage - damage) / maxDamage;
        }
        long levels = stack.getEnchantments().values().stream().mapToLong(Integer::longValue).sum();
        var stored = stack.getData(DataComponentTypes.STORED_ENCHANTMENTS);
        if (stored != null) {
            levels += stored.enchantments().values().stream().mapToLong(Integer::longValue).sum();
        }
        value += levels * enchantmentBonus;

        List<ItemStack> contents = new ArrayList<>();
        var container = stack.getData(DataComponentTypes.CONTAINER);
        if (container != null) {
            contents.addAll(container.contents());
        }
        var bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
        if (bundle != null) {
            contents.addAll(bundle.contents());
        }
        for (ItemStack inside : contents) {
            if (Items.isEmpty(inside)) {
                continue;
            }
            long price = depth < 3 ? each(inside, depth + 1) : 0;
            // Something that cannot be sold must not disappear along with its box.
            if (price <= 0) {
                return 0;
            }
            value += price * inside.getAmount();
        }
        // A worn-out item is still worth a token amount.
        return Math.max(1, value);
    }
}
