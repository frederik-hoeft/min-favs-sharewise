/** Canonical JSON integer syntax; never parse through a JS number. */
export function parseInteger(value: unknown): bigint {
    if (typeof value !== 'string' || !/^(?:0|-?[1-9][0-9]*)$/.test(value)) {
        throw new RangeError('Expected canonical decimal integer');
    }
    return BigInt(value);
}

export const MAX_INT8 = BigInt('9223372036854775807');
const ZERO = BigInt(0);

export class Currency {
    constructor(readonly code: string, readonly symbol: string, readonly minorDigits: number) {
        if (!Number.isSafeInteger(minorDigits) || minorDigits < 0 || minorDigits > 20) {
            throw new RangeError('Invalid currency precision');
        }
        Object.freeze(this);
    }

    get scale(): bigint {
        return BigInt(10) ** BigInt(this.minorDigits);
    }

    format(amount: bigint, locale = 'en-US'): string {
        const magnitude = amount < ZERO ? -amount : amount;
        const whole = magnitude / this.scale;
        const fraction = (magnitude % this.scale).toString().padStart(this.minorDigits, '0');
        const formatter = new Intl.NumberFormat(locale, {
            style: 'currency', currency: this.code,
            minimumFractionDigits: this.minorDigits, maximumFractionDigits: this.minorDigits,
        });
        // Negative sub-unit values still need the locale's negative pattern.
        const signedWhole = amount < ZERO ? (whole === ZERO ? -0 : -whole) : whole;
        const digits = new Intl.NumberFormat(locale, { useGrouping: false });
        return formatter.formatToParts(signedWhole).map(part => part.type === 'fraction'
            ? Array.from(fraction, digit => digits.format(Number(digit))).join('') : part.value).join('');
    }

    parse(input: string): Money {
        if (!/^[0-9]+(?:\.[0-9]+)?$/.test(input)) throw new RangeError('Invalid decimal amount');
        const [whole, fraction = ''] = input.split('.');
        if (fraction.length > this.minorDigits) throw new RangeError('Excess fractional digits');
        return new Money(BigInt(whole) * this.scale + BigInt(fraction.padEnd(this.minorDigits, '0') || '0'), this);
    }
}

export const EUR = new Currency('EUR', '€', 2);

export class Money {
    constructor(readonly amountMinor: bigint, readonly currency: Currency = EUR) {
        Object.freeze(this);
    }

    private assertCurrency(other: Money): void {
        if (this.currency !== other.currency) throw new RangeError('Currency mismatch');
    }

    add(other: Money): Money {
        this.assertCurrency(other);
        return new Money(this.amountMinor + other.amountMinor, this.currency);
    }

    subtract(other: Money): Money {
        this.assertCurrency(other);
        return new Money(this.amountMinor - other.amountMinor, this.currency);
    }

    compareTo(other: Money): number {
        this.assertCurrency(other);
        return this.amountMinor < other.amountMinor ? -1 : this.amountMinor > other.amountMinor ? 1 : 0;
    }

    toString(locale?: string): string {
        return this.currency.format(this.amountMinor, locale);
    }

    /** Exact ungrouped decimal text; operation-specific input validation is separate. */
    toInput(): string {
        const { scale, minorDigits } = this.currency;
        const magnitude = this.amountMinor < ZERO ? -this.amountMinor : this.amountMinor;
        return `${this.amountMinor < ZERO ? '-' : ''}${magnitude / scale}${minorDigits ? '.' + (magnitude % scale).toString().padStart(minorDigits, '0') : ''}`;
    }
}

export function isExpenseAmount(amount: Money, positive = false): boolean {
    return amount.currency === EUR && amount.amountMinor >= (positive ? BigInt(1) : ZERO) && amount.amountMinor <= MAX_INT8;
}
