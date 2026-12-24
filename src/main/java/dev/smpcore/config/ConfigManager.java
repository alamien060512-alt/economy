package dev.smpcore.config;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;
import java.util.logging.Level;

/** Loads, caches and saves every YAML file of the plugin. */
public final class ConfigManager {

    public enum ConfigFile {
        MAIN("config.yml", true),
        PRICES("prices.yml", false),
        VALUES("values.yml", true),
        RULES("rules.yml", false),
        KIT("kit.yml", false),
        SEASONS("seasons.yml", false),
        SHOP("shop.yml", false),
        SHARD_SHOP("shardshop.yml", false),
        CRATES("crates.yml", false),
        SPAWNERS("spawners.yml", false),
        SCOREBOARD("scoreboard.yml", true),
        WARPS("warps.yml", false);

        private final String fileName;
        /** Whether missing keys fall back to the bundled file. Off for lists admins may delete entries from. */
        private final boolean mergeDefaults;

        ConfigFile(String fileName, boolean mergeDefaults) {
            this.fileName = fileName;
            this.mergeDefaults = mergeDefaults;
        }

        public String fileName() {
            return fileName;
        }
    }

    private final JavaPlugin plugin;
    private final Map<ConfigFile, FileConfiguration> loaded = new EnumMap<>(ConfigFile.class);

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        for (ConfigFile file : ConfigFile.values()) {
            loaded.put(file, read(file));
        }
        validatePrices();
    }

    public FileConfiguration get(ConfigFile file) {
        return loaded.get(file);
    }

    public FileConfiguration main() {
        return loaded.get(ConfigFile.MAIN);
    }

    public void save(ConfigFile file) {
        try {
            loaded.get(file).save(new File(plugin.getDataFolder(), file.fileName()));
        } catch (IOException exception) {
            plugin.getLogger().log(Level.SEVERE, "Could not save " + file.fileName(), exception);
        }
    }

    private FileConfiguration read(ConfigFile file) {
        File target = new File(plugin.getDataFolder(), file.fileName());
        if (!target.exists()) {
            plugin.saveResource(file.fileName(), false);
        }
        YamlConfiguration configuration = new YamlConfiguration();
        try {
            configuration.load(target);
        } catch (IOException | InvalidConfigurationException exception) {
            plugin.getLogger().log(Level.SEVERE,
                    file.fileName() + " is invalid; using the bundled defaults until it is fixed.", exception);
            return bundled(file);
        }
        if (file.mergeDefaults) {
            configuration.setDefaults(bundled(file));
        }
        return configuration;
    }

    private YamlConfiguration bundled(ConfigFile file) {
        try (InputStream stream = plugin.getResource(file.fileName())) {
            if (stream == null) {
                throw new IllegalStateException("Missing bundled resource " + file.fileName());
            }
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                return YamlConfiguration.loadConfiguration(reader);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read bundled " + file.fileName(), exception);
        }
    }

    private void validatePrices() {
        ConfigurationSection prices = loaded.get(ConfigFile.PRICES).getConfigurationSection("prices");
        if (prices == null) {
            plugin.getLogger().warning("prices.yml has no 'prices' section.");
            return;
        }
        for (String key : prices.getKeys(false)) {
            if (Material.matchMaterial(key) == null) {
                plugin.getLogger().warning("prices.yml: unknown material '" + key + "'.");
                continue;
            }
            double buy = prices.getDouble(key + ".buy-price", -1);
            double sell = prices.getDouble(key + ".sell-price", -1);
            if (buy > 0 && sell >= buy) {
                plugin.getLogger().warning("prices.yml: " + key + " sells for at least its buy price.");
            }
        }
    }
}
