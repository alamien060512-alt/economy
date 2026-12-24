package dev.smpcore.util;

import org.bukkit.entity.Player;

/** Detects players who joined from Bedrock Edition through Geyser and Floodgate. */
public final class Bedrock {

    private Bedrock() {
    }

    /** Floodgate builds UUIDs from the Xbox id, leaving the upper half zero; Java accounts never do. */
    public static boolean is(Player player) {
        return player.getUniqueId().getMostSignificantBits() == 0;
    }
}
