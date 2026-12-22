package dev.smpcore.util;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

/** Reads and writes locations as plain YAML sections. */
public final class Locations {

    private Locations() {
    }

    public static void write(ConfigurationSection config, String path, Location location) {
        config.set(path + ".world", location.getWorld().getName());
        config.set(path + ".x", location.getX());
        config.set(path + ".y", location.getY());
        config.set(path + ".z", location.getZ());
        config.set(path + ".yaw", (double) location.getYaw());
        config.set(path + ".pitch", (double) location.getPitch());
    }

    /** Returns null if the location is unset or its world is not loaded. */
    public static Location read(ConfigurationSection config, String path) {
        String name = config.getString(path + ".world");
        World world = name == null ? null : Bukkit.getWorld(name);
        if (world == null) {
            return null;
        }
        return new Location(world, config.getDouble(path + ".x"), config.getDouble(path + ".y"),
                config.getDouble(path + ".z"), (float) config.getDouble(path + ".yaw"),
                (float) config.getDouble(path + ".pitch"));
    }
}
