package de.hsh.favs.sharewise.finance.internal.accounting;

/** Fixed MVP denomination. No currency is selected by clients or stored per expense. */
public enum Currency {
    EUR(2);

    private final int minorDigits;

    Currency(int minorDigits) {
        this.minorDigits = minorDigits;
    }

    public int minorDigits() {
        return minorDigits;
    }
}
