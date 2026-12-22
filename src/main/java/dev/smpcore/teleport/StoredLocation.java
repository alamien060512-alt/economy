package dev.smpcore.teleport;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import java.sql.ResultSet;
import java.sql.SQLException;

/** A position saved by world name, so it survives the world not being loaded. */
public record StoredLocation(String world, double x, double y, double z, float yaw, float pitch) {

    public static StoredLocation of(Location location) {
        return new StoredLocation(location.getWorld().getName(), location.getX(), location.getY(), location.getZ(),
                location.getYaw(), location.getPitch());
    }

    /** Reads world, x, y, z, yaw and pitch from six consecutive columns. */
    public static StoredLocation read(ResultSet result, int first) throws SQLException {
        return new StoredLocation(result.getString(first), result.getDouble(first + 1), result.getDouble(first + 2),
                result.getDouble(first + 3), result.getFloat(first + 4), result.getFloat(first + 5));
    }

    /** Null if the world is not loaded. */
    public Location toLocation() {
        World loaded = Bukkit.getWorld(world);
        return loaded == null ? null : new Location(loaded, x, y, z, yaw, pitch);
    }
}
