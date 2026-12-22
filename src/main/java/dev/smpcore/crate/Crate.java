package dev.smpcore.crate;

import dev.smpcore.item.shard.ShardItemType;
import org.bukkit.Material;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** A crate from crates.yml. */
public record Crate(String id, String displayName, Material icon, List<Reward> rewards) {

    public enum RewardType {
        ITEM,
        MONEY,
        SHARDS,
        KEY,
        SHARD_ITEM,
        COMMAND
    }

    /**
     * @param amount cents for money, otherwise a count
     * @param target crate id for keys, command line for commands
     */
    public record Reward(RewardType type, int weight, Material icon, String name, Material material, long amount,
                         String target, ShardItemType item) {
    }

    public long totalWeight() {
        return rewards.stream().mapToLong(Reward::weight).sum();
    }

    /** A weighted random reward. The crate must not be empty. */
    public Reward roll() {
        long pick = ThreadLocalRandom.current().nextLong(totalWeight());
        for (Reward reward : rewards) {
            pick -= reward.weight();
            if (pick < 0) {
                return reward;
            }
        }
        return rewards.getLast();
    }
}
