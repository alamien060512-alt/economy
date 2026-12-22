package dev.smpcore.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.OptionalLong;

/** Money, number and duration formatting. Money is handled as integer cents everywhere. */
public final class Formats {

    private static final String[] SUFFIXES = {"", "K", "M", "B", "T"};
    private static volatile String currencySymbol = "$";

    private Formats() {
    }

    public static void setCurrencySymbol(String symbol) {
        currencySymbol = symbol;
    }

    /** Converts a configured decimal amount to cents. */
    public static long toCents(double amount) {
        return BigDecimal.valueOf(amount).movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValue();
    }

    /**
     * Parses player input such as {@code 250}, {@code 1,000.50} or {@code 2.5m} into cents.
     * Returns empty for anything that is not a positive amount.
     */
    public static OptionalLong parseCents(String input) {
        String value = input.trim().replace(",", "").toUpperCase(Locale.ROOT);
        if (value.isEmpty() || value.length() > 20) {
            return OptionalLong.empty();
        }
        int exponent = 0;
        for (int i = 1; i < SUFFIXES.length; i++) {
            if (value.endsWith(SUFFIXES[i])) {
                exponent = i * 3;
                value = value.substring(0, value.length() - 1);
                break;
            }
        }
        if (!value.matches("\\d+(\\.\\d+)?|\\.\\d+")) {
            return OptionalLong.empty();
        }
        try {
            long cents = new BigDecimal(value).movePointRight(exponent + 2)
                    .setScale(0, RoundingMode.DOWN).longValueExact();
            return cents > 0 ? OptionalLong.of(cents) : OptionalLong.empty();
        } catch (ArithmeticException exception) {
            return OptionalLong.empty();
        }
    }

    /** {@code $1,234.50} */
    public static String money(long cents) {
        return currencySymbol + decimal("#,##0.00", BigDecimal.valueOf(cents, 2));
    }

    /** {@code $1.2M}; rounds down so a balance is never overstated. */
    public static String shortMoney(long cents) {
        BigDecimal value = BigDecimal.valueOf(cents, 2);
        int index = 0;
        BigDecimal thousand = BigDecimal.valueOf(1000);
        while (value.compareTo(thousand) >= 0 && index < SUFFIXES.length - 1) {
            value = value.movePointLeft(3);
            index++;
        }
        return currencySymbol + decimal("0.##", value) + SUFFIXES[index];
    }

    public static String number(long value) {
        return decimal("#,##0", BigDecimal.valueOf(value));
    }

    /** {@code 3d 14h 22m}, or {@code 45s} below one minute. */
    public static String duration(long totalSeconds) {
        long seconds = Math.max(0, totalSeconds);
        long days = seconds / 86_400;
        long hours = seconds % 86_400 / 3_600;
        long minutes = seconds % 3_600 / 60;
        if (days > 0) {
            return days + "d " + hours + "h " + minutes + "m";
        }
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        return minutes > 0 ? minutes + "m " + seconds % 60 + "s" : seconds + "s";
    }

    private static String decimal(String pattern, BigDecimal value) {
        DecimalFormat format = new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.US));
        format.setRoundingMode(RoundingMode.DOWN);
        return format.format(value);
    }
}
