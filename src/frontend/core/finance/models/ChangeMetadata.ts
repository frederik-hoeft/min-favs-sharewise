import type { FinancialRevision } from '../identifiers.ts';

export interface ChangeMetadata {
    readonly actorId: string;
    readonly revision: FinancialRevision;
    readonly createdAt: string;
}

export interface VersionedFinancialEntity {
    readonly key: string;
    readonly change: ChangeMetadata;
}
