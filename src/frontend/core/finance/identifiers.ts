import { MAX_INT8, parseInteger } from './money.ts';

export function isCanonicalUuid(value: unknown): value is string {
    return typeof value === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value);
}

/** Group coordinates and entity versions are not monetary values. */
export class FinancialRevision {
    private constructor(readonly value: bigint) { Object.freeze(this); }

    static parse(value: unknown, positive = false): FinancialRevision {
        const parsed = parseInteger(value);
        if (parsed < BigInt(positive ? 1 : 0) || parsed > MAX_INT8) throw new RangeError('Invalid financial revision');
        return new FinancialRevision(parsed);
    }

    compareTo(other: FinancialRevision): number {
        return this.value < other.value ? -1 : this.value > other.value ? 1 : 0;
    }

    toString(): string { return this.value.toString(); }
}
