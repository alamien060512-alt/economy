package dev.smpcore.util;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;

/** A block position that stays valid while its world is unloaded. */
public record BlockKey(String world, int x, int y, int z) {

    public static BlockKey of(Block block) {
        return new BlockKey(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    /** The block, or null if its world or chunk is not loaded. Never loads a chunk. */
    public Block loadedBlock() {
        World loaded = Bukkit.getWorld(world);
        return loaded != null && loaded.isChunkLoaded(x >> 4, z >> 4) ? loaded.getBlockAt(x, y, z) : null;
    }
}
