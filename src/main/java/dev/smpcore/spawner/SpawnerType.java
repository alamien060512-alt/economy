package dev.smpcore.spawner;

import org.bukkit.Material;
import org.bukkit.entity.EntityType;

import java.util.List;

/** One entry of spawners.yml. */
public record SpawnerType(String id, String displayName, EntityType entity, List<Loot> loot) {

    public record Loot(Material material, int min, int max, double chance) {
    }
}
