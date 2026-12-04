import { randomUUID } from 'node:crypto';
import { expect } from 'vitest';
import { createIdentityRuntime, type IdentityRuntime } from '@/core/identity';
import { type ApiClient } from '@/lib/api';
import { ControlledLocks } from '../identity/support.ts';
import { DeployedHttpsTransport, type Trace } from './https-transport.ts';

/** An isolated real IAM account and client over the Compose HTTPS edge. */
export class DeployedAccount {
    readonly transport: DeployedHttpsTransport = new DeployedHttpsTransport();
    readonly credentials = { email: `authorization-${randomUUID()}@example.invalid`, password: randomUUID() + randomUUID() };
    readonly runtime: IdentityRuntime;
    readonly api: ApiClient;
    protected offset: number = 0;

    constructor(options: { credentialCapacity?: number; requirementBucketCapacity?: number } = {}) {
        const locks = new ControlledLocks();
        this.runtime = createIdentityRuntime({ origin: this.transport.origin, fetchImpl: this.transport.fetch,
            locks: () => locks.manager, channel: () => undefined, attestationCaches: { now: () => Date.now() + this.offset, ...options } });
        this.api = this.runtime.api;
    }

    async register(): Promise<void> {
        await this.runtime.auth.register({ ...this.credentials, displayName: 'Authorization smoke' });
        // Existing disposable test seam for Group's user projection; never seeds Finance.
        await this.api.post<void>('/smoke/v1/seed-user', undefined, { expectedStatus: 204 });
    }

    get traces(): Trace[] { return this.transport.traces; }

    async step(action: () => Promise<unknown>, statuses: readonly number[]): Promise<Trace[]> {
        const from: number = this.traces.length;
        await action();
        const trace: Trace[] = this.traces.slice(from);
        expect(trace.map(item => item.status)).toEqual(statuses);
        return trace;
    }

    async dispose(): Promise<void> {
        try { if (this.runtime.session.getSnapshot().status === 'authenticated') await this.runtime.auth.logout(); }
        finally { this.runtime.dispose(); }
    }
}
