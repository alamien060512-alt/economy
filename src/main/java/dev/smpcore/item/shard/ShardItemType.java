package dev.smpcore.item.shard;

import org.bukkit.Material;

import java.util.Locale;

/** The five timed shard items. */
public enum ShardItemType {
    PICKAXE(Material.NETHERITE_PICKAXE, "<light_purple><bold>Shard Pickaxe", 24, "Mines a 3x3 area"),
    SHOVEL(Material.NETHERITE_SHOVEL, "<light_purple><bold>Shard Shovel", 24, "Digs a 3x3 area"),
    AXE(Material.NETHERITE_AXE, "<light_purple><bold>Shard Axe", 24, "Fells whole trees"),
    SELLAXE(Material.GOLDEN_AXE, "<gold><bold>Sell Axe", 24, "Break a chest or barrel to sell its contents"),
    ELYTRA(Material.ELYTRA, "<dark_purple><bold>Amethyst Elytra", 5, "Unbreakable, with an amethyst trail");

    private final Material material;
    private final String displayName;
    private final int defaultHours;
    private final String description;

    ShardItemType(Material material, String displayName, int defaultHours, String description) {
        this.material = material;
        this.displayName = displayName;
        this.defaultHours = defaultHours;
        this.description = description;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public Material material() {
        return material;
    }

    public String displayName() {
        return displayName;
    }

    public int defaultHours() {
        return defaultHours;
    }

    public String description() {
        return description;
    }

    /** Returns null for an unknown id. */
    public static ShardItemType byId(String id) {
        for (ShardItemType type : values()) {
            if (type.id().equalsIgnoreCase(id)) {
                return type;
            }
        }
        return null;
    }
}
