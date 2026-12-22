package dev.smpcore.placeholder;

/** Values a module can supply from memory, overriding the periodically refreshed database snapshot. */
public enum LiveStat {
    MONEY_CENTS,
    SHARDS,
    PLAYTIME_SECONDS,
    COMBAT_SECONDS,
    /** 1 when the player is inside the AFK zone. */
    AFK_ZONE
}
