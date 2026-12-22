package dev.smpcore.database;

/**
 * Thrown inside a transaction when an action is not allowed (not enough money, listing already sold).
 * The transaction rolls back and the message, in MiniMessage, is shown to the player.
 */
public final class TradeException extends RuntimeException {

    public TradeException(String message) {
        super(message, null, false, false);
    }
}
