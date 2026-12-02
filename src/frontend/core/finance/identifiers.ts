export function isCanonicalUuid(value: unknown): value is string {
    return typeof value === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value);
}

/** Group coordinates and entity versions are not monetary values. */
export class FinancialRevision {
    private constructor(readonly value: string) { Object.freeze(this); }

    static parse(value: unknown, positive = false): FinancialRevision {
        if (typeof value !== 'string' || value.length !== 16 || !/^[0-7][0-9a-f]{15}$/.test(value) ||
            (positive && value === '0000000000000000')) throw new RangeError('Invalid financial revision');
        return new FinancialRevision(value);
    }

    compareTo(other: FinancialRevision): number {
        return this.value < other.value ? -1 : this.value > other.value ? 1 : 0;
    }

    /** Canonical token for wire serialization and identity comparisons. */
    toString(): string { return this.value; }

    /** Exact successor for correlating group-head transition acknowledgments. */
    successor(): FinancialRevision {
        return FinancialRevision.parse((BigInt(`0x${this.value}`) + BigInt(1)).toString(16).padStart(16, '0'));
    }

    /** Decimal label; never convert a revision to a JS number. */
    toDecimalString(): string { return BigInt(`0x${this.value}`).toString(); }
}
