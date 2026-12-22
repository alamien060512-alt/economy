package dev.smpcore.economy;

/** Counter columns of the stats table. */
public enum Stat {
    KILLS("kills"),
    DEATHS("deaths"),
    PLAYTIME_SECONDS("playtime_seconds"),
    MONEY_SPENT("money_spent_cents"),
    MONEY_EARNED("money_earned_cents"),
    BOUNTIES_CLAIMED("bounties_claimed"),
    BLOCKS_MINED("blocks_mined"),
    MARKET_SALES("market_sales"),
    MARKET_PURCHASES("market_purchases");

    private final String column;

    Stat(String column) {
        this.column = column;
    }

    public String column() {
        return column;
    }
}
