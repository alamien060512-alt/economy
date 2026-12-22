package dev.smpcore.setting;

import java.util.Locale;

/** Every per-player preference and its default. Values are stored as strings. */
public enum Setting {
    SCOREBOARD("true"),
    MONEY_NAMETAGS("true"),
    ITEM_WORTH_LORE("true"),
    ACTION_BAR("true"),
    KILL_DEATH_MESSAGES("true"),
    BOUNTY_ALERTS("true"),

    DESTROY_PEARLS_ON_DEATH("true"),
    MOB_SPAWNING("true"),
    PHANTOM_SPAWNING("true"),
    AUTO_PICKUP("false"),
    PAY("ANYONE"),

    FAST_CRYSTAL("true"),
    MINIMAL_PARTICLES("false"),
    COMBAT_TIMER("true"),
    KILL_EFFECTS("true"),
    LOW_GEAR_ALERT("true"),

    PUBLIC_CHAT("true"),
    DIRECT_MESSAGES("ANYONE"),
    SHARE_BROADCASTS("true"),
    MENTION_SOUND("true"),

    TPA_AUTO_ACCEPT("false"),
    TPAHERE_AUTO_ACCEPT("false"),
    TPA_REQUESTS("ANYONE"),

    PRIVATE_TRANSACTIONS("true"),
    FRIEND_DEATH_ALERTS("true"),
    FRIEND_JOIN_ALERTS("true");

    private final String defaultValue;

    Setting(String defaultValue) {
        this.defaultValue = defaultValue;
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public String defaultValue() {
        return defaultValue;
    }
}
