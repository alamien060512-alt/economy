package dev.smpcore.spawner;

import dev.smpcore.util.BlockKey;
import org.bukkit.Material;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/** A placed, stacked spawner. Only touched on the main thread. */
final class Spawner {

    final long id;
    final BlockKey position;
    final SpawnerType type;
    final Map<Material, Long> drops = new EnumMap<>(Material.class);
    int count;
    UUID hologram;
    boolean dirty;
    /** Set while a sale of the contents is being written; blocks selling, dropping and mining. */
    boolean locked;

    Spawner(long id, BlockKey position, SpawnerType type, int count) {
        this.id = id;
        this.position = position;
        this.type = type;
        this.count = count;
    }

    long storedItems() {
        return drops.values().stream().mapToLong(Long::longValue).sum();
    }

    void addDrops(Map<Material, Long> items) {
        items.forEach((material, amount) -> drops.merge(material, amount, Long::sum));
        dirty = true;
    }
}
