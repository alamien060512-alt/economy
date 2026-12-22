package dev.smpcore.setting;

/** Who may interact with a player. */
public enum PrivacyTier {
    NOBODY,
    FRIENDS,
    ANYONE;

    public PrivacyTier next() {
        return values()[(ordinal() + 1) % values().length];
    }

    public boolean allows(boolean isFriend) {
        return this == ANYONE || this == FRIENDS && isFriend;
    }
}
