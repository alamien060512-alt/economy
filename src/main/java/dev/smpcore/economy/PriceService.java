package dev.smpcore.economy;

import dev.smpcore.util.Formats;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

import java.util.EnumMap;
import java.util.Map;

/** Server prices from prices.yml. Zero means the server does not trade the item that way. */
public final class PriceService {

    public record Price(long buyCents, long sellCents) {
    }

    private static final Price NONE = new Price(0, 0);
    private final Map<Material, Price> prices;

    public PriceService(ConfigurationSection section) {
        Map<Material, Price> loaded = new EnumMap<>(Material.class);
        if (section != null) {
            for (String key : section.getKeys(false)) {
                Material material = Material.matchMaterial(key);
                if (material != null) {
                    loaded.put(material, new Price(
                            Math.max(0, Formats.toCents(section.getDouble(key + ".buy-price", -1))),
                            Math.max(0, Formats.toCents(section.getDouble(key + ".sell-price", -1)))));
                }
            }
        }
        this.prices = Map.copyOf(loaded);
    }

    public long buyCents(Material material) {
        return prices.getOrDefault(material, NONE).buyCents();
    }

    public long sellCents(Material material) {
        return prices.getOrDefault(material, NONE).sellCents();
    }
}
