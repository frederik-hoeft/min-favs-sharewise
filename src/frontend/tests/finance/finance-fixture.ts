import { FinancialRevision, isCanonicalUuid } from '@/core/finance/identifiers';
import { Money } from '@/core/finance/money';
import { ExpenseAmount } from '@/core/finance/expense-amount';
import { calculateSplit } from '@/core/finance/splitting';
import type { SplitConfiguration, ActorRef, FinancialState } from '@/core/finance/models';
import { validateExpenseMetadata } from '@/core/finance/metadata-validation';
import { stripJavaWhitespace } from '@/lib/text-validation';

export const GROUP = '10000000-0000-4000-8000-000000000001';
export const ALICE = '20000000-0000-4000-8000-000000000001';
export const BOB = '20000000-0000-4000-8000-000000000002';
export const CHARLIE = '20000000-0000-4000-8000-000000000003';

interface Share { participantId: string; amountMinor: number }
interface Version {
    key: string; revision: string; change: { revision: string; actorId: string; createdAt: string }; payerId: string; name: string; description: string | null;
    totalAmountMinor: number; splitStrategy: 'equal' | 'fixed'; participantCount: number; allocations: Share[];
    deleted: boolean;
}
type Entry = { revision: string; actorId: string; createdAt: string } & (
    { subject: 'expense'; kind: 'create' | 'update' | 'delete'; expense: { key: string; name: string; payerId: string; totalAmountMinor: number } } |
    { subject: 'group'; kind: 'update'; newState: FinancialState });
interface Group {
    ready: boolean; head: bigint; states: { revision: bigint; state: FinancialState }[];
    actors: Map<string, ActorRef['status']>; versions: Version[]; history: Entry[];
}
function json(value: unknown, status = 200): Response {
    return new Response(JSON.stringify(value), { status, headers: { 'content-type': 'application/json' } });
}
class Rejection extends Error {
    constructor(readonly status: number, readonly code: string) { super(code); }
}
function reject(status: number, code: string): never { throw new Rejection(status, code); }
function invalid(): never { return reject(400, 'validation_failed'); }
function object(value: unknown): Record<string, unknown> {
    if (!value || typeof value !== 'object' || Array.isArray(value)) return invalid();
    return value as Record<string, unknown>;
}
function array(value: unknown): unknown[] { if (!Array.isArray(value)) return invalid(); return value; }
function uuid(value: unknown): string { if (!isCanonicalUuid(value)) return invalid(); return value; }
const MAX_REVISION = BigInt('9223372036854775807');
function revisionToken(value: bigint): string { return value.toString(16).padStart(16, '0'); }
function revision(value: unknown, positive = false): bigint {
    try { return BigInt(`0x${FinancialRevision.parse(value, positive).value}`); } catch { return invalid(); }
}
function amount(value: unknown): Money {
    if (typeof value !== 'number' || !Number.isSafeInteger(value)) return invalid();
    return new Money(BigInt(value));
}
function publicVersion(v: Version) {
    const { deleted: _deleted, revision: _revision, ...result } = v;
    void _deleted; void _revision;
    return result;
}
function summary(v: Version) {
    const { allocations: _allocations, ...result } = publicVersion(v);
    void _allocations;
    return result;
}
function effective(group: Group, bound: bigint): Version[] {
    const latest = new Map<string, Version>();
    for (const v of group.versions) if (BigInt(`0x${v.revision}`) <= bound) latest.set(v.key, v);
    return [...latest.values()].filter(v => !v.deleted).sort((a, b) => BigInt(`0x${a.revision}`) > BigInt(`0x${b.revision}`) ? -1 : 1);
}
function refs(group: Group, ids?: ReadonlySet<string>): ActorRef[] {
    return [...group.actors].filter(([id]) => !ids || ids.has(id)).map(([userId, status]) => ({ userId, status }));
}
function snapshot(groupId: string, group: Group, bound: bigint) {
    const state = [...group.states].reverse().find(s => s.revision <= bound)!.state;
    return { groupId, revision: revisionToken(bound), state };
}

/** Test-only HTTP provider, not a Unicode-policy oracle. Script full provider text-policy rejections in consumer tests. Each instance owns its state. */
export class FinanceFixture {
    private readonly groups = new Map<string, Group>();
    private nextKey = 1;
    callerId = ALICE;
    denied = false;
    administrator = true;
    authorityUnavailable = false;
    loseNextMutationResponse = false;
    readonly requests: { method: string; url: string; body: unknown }[] = [];

    constructor() { this.addGroup(GROUP); }

    addGroup(id: string): void {
        this.groups.set(id, { ready: true, head: BigInt(0), states: [{ revision: BigInt(0), state: 'open' }],
            actors: new Map([[ALICE, 'active'], [BOB, 'active'], [CHARLIE, 'active']]), versions: [], history: [] });
    }
    private group(id: string): Group { const group = this.groups.get(id); if (!group) throw new Error('Unknown fixture group'); return group; }
    setReady(ready: boolean, id = GROUP): void { this.group(id).ready = ready; }
    setActor(actorId: string, status: ActorRef['status'] | null, id = GROUP): void {
        const group = this.group(id);
        const actors = group.actors;
        if (status === null && group.versions.some(v => v.payerId === actorId || v.allocations.some(a => a.participantId === actorId))) {
            throw new Error('Replicated actors referenced by history must be retained');
        }
        if (status === null) actors.delete(actorId); else actors.set(actorId, status);
    }
    /** Prepare a legacy persisted equal allocation before exercising the current correction contract. */
    seedLegacyEqualShares(key: string, shares: readonly Share[], id = GROUP): void {
        const group = this.group(id);
        const version = group.versions.at(-1);
        if (!version || version.key !== key || version.deleted || version.splitStrategy !== 'equal' || group.versions.filter(v => v.key === key).length !== 1) throw new Error('Expected newly seeded equal expense');
        const originalIds = new Set(version.allocations.map(a => a.participantId));
        if (shares.length !== originalIds.size || new Set(shares.map(a => a.participantId)).size !== shares.length || shares.some(a => !originalIds.has(a.participantId) || !Number.isSafeInteger(a.amountMinor) || !ExpenseAmount.tryFromMoney(new Money(BigInt(a.amountMinor)))) || shares.reduce((sum, a) => sum + BigInt(a.amountMinor), BigInt(0)) !== BigInt(version.totalAmountMinor)) throw new Error('Invalid seeded shares');
        group.versions[group.versions.length - 1] = { ...version, allocations: shares.map(a => ({ ...a })) };
    }
    setState(state: FinancialState, id = GROUP): void {
        const group = this.group(id);
        const next = group.head + BigInt(1);
        group.states.push({ revision: next, state });
        group.history.push({ ...this.entry(next), subject: 'group', kind: 'update', newState: state });
        group.head = next;
    }
    private entry(next: bigint) { return { revision: revisionToken(next), actorId: this.callerId, createdAt: '2026-11-28T12:00:00Z' }; }

    readonly fetch: typeof fetch = async (input, init) => {
        const url = new URL(typeof input === 'string' ? input : input instanceof URL ? input.href : input.url);
        const method = init?.method ?? 'GET';
        let body: unknown;
        try { body = typeof init?.body === 'string' ? JSON.parse(init.body) : undefined; } catch { return json({ code: 'validation_failed' }, 400); }
        this.requests.push({ method, url: url.href, body });
        try {
            return this.dispatch(url, method, body);
        } catch (error) {
            if (error instanceof Rejection) return json({ code: error.code, title: error.code, status: error.status }, error.status);
            throw error;
        }
    };

    private dispatch(url: URL, method: string, body: unknown): Response {
        const match = /^\/api\/finance\/v1\/groups\/([^/]+)\/(expenses|actors|balances|history|transitions)(?:\/([^/]+)(\/history)?)?$/.exec(url.pathname);
        if (!match || this.denied || !this.groups.has(match[1])) return reject(404, 'group_not_found');
        const [, groupId, resource, key, entityHistory] = match;
        const group = this.group(groupId);
        if (!group.ready) return reject(409, 'finance_group_not_ready');
        if (method === 'GET') {
            let bound = group.head;
            if (url.searchParams.has('maxRevision')) {
                try { bound = BigInt(`0x${FinancialRevision.parse(url.searchParams.get('maxRevision')).value}`); }
                catch { return reject(400, 'finance_invalid_revision'); }
                if (bound > group.head || resource === 'actors') return reject(400, 'finance_invalid_revision');
            }
            const head = snapshot(groupId, group, bound);
            const items = effective(group, bound);
            if (resource === 'actors') return json({ ...head, items: refs(group) });
            if (resource === 'history' || entityHistory) {
                const entries = group.history.filter(e => BigInt(`0x${e.revision}`) <= bound && (!entityHistory || e.subject === 'expense' && e.expense.key === key)).reverse();
                if (entityHistory && entries.length === 0) return reject(404, 'finance_expense_not_found');
                return json({ ...head, items: entries });
            }
            if (resource === 'balances') {
                const values = new Map<string, bigint>();
                for (const [id, status] of group.actors) if (status === 'active' || id === this.callerId) values.set(id, BigInt(0));
                let total = BigInt(0);
                const add = (id: string, delta: bigint) => values.set(id, (values.get(id) ?? BigInt(0)) + delta);
                for (const v of items) {
                    const amount = BigInt(v.totalAmountMinor);
                    total += amount;
                    add(v.payerId, amount);
                    for (const a of v.allocations) add(a.participantId, -BigInt(a.amountMinor));
                }
                let remaining = BigInt(0);
                const balances = [...values].map(([userId, value]) => {
                    if (value > BigInt(0)) remaining += value;
                    return { userId, status: group.actors.get(userId), balance: { amountMinor: value.toString() } };
                });
                return json({ ...head, totalExpenses: { amountMinor: total.toString() }, remaining: { amountMinor: remaining.toString() }, items: balances });
            }
            const ids = new Set([this.callerId]);
            if (key) {
                const v = items.find(v => v.key === key);
                if (!v) return reject(404, 'finance_expense_not_found');
                ids.add(v.payerId); ids.add(v.change.actorId);
                for (const a of v.allocations) ids.add(a.participantId);
                return json({ ...head, expense: publicVersion(v), actors: refs(group, ids) });
            }
            for (const v of items) { ids.add(v.payerId); ids.add(v.change.actorId); }
            return json({ ...head, items: items.map(summary), actors: refs(group, ids) });
        }
        if (resource === 'transitions' && method === 'POST' && !key) {
            this.requireActive(group, this.callerId);
            if (!this.administrator) return reject(403, 'admin_required');
            const input = object(body);
            const target = input.newState;
            if (target !== 'open' && target !== 'closed' && target !== 'archived') return invalid();
            if (target === 'archived' && this.authorityUnavailable) return reject(503, 'finance_authority_unavailable');
            const current = group.states.at(-1)!.state;
            if (current === 'archived') return reject(409, 'finance_group_archived');
            if (revision(input.expectedRevision) !== group.head) return reject(409, 'finance_group_revision_conflict');
            if (target === current) return reject(409, 'finance_invalid_transition');
            if (target === 'archived') {
                const positions = new Map<string, bigint>();
                const add = (id: string, value: bigint) => positions.set(id, (positions.get(id) ?? BigInt(0)) + value);
                for (const v of effective(group, group.head)) {
                    add(v.payerId, BigInt(v.totalAmountMinor));
                    for (const a of v.allocations) add(a.participantId, -BigInt(a.amountMinor));
                }
                if ([...positions.values()].some(value => value !== BigInt(0))) return reject(409, 'finance_group_unsettled');
            }
            if (group.head === MAX_REVISION) return reject(500, 'finance_aggregate_out_of_range');
            this.setState(target, groupId);
            if (this.loseNextMutationResponse) { this.loseNextMutationResponse = false; throw new Error('Simulated lost committed response'); }
            return json(snapshot(groupId, group, group.head));
        }
        if (resource !== 'expenses' || !['POST', 'PUT', 'DELETE'].includes(method) || (method === 'POST' ? key !== undefined : key === undefined)) return reject(404, 'http_error');
        if (group.states.at(-1)?.state !== 'open') return reject(409, 'finance_group_not_open');
        this.requireActive(group, this.callerId);
        const existing = key ? effective(group, group.head).find(v => v.key === key) : undefined;
        if (key && !existing) return reject(404, 'finance_expense_not_found');
        if (existing && existing.payerId !== this.callerId) return reject(403, 'finance_payer_required');
        const input = method === 'DELETE' ? undefined : object(body);
        if (existing && revision(method === 'DELETE' ? url.searchParams.get('expectedRevision') : input?.expectedRevision, true) !== BigInt(`0x${existing.revision}`)) {
            return reject(409, 'finance_expense_version_conflict');
        }
        const next = group.head + BigInt(1);
        if (next > MAX_REVISION) return reject(500, 'finance_aggregate_out_of_range');
        const newKey = key ?? `30000000-0000-4000-8000-${this.nextKey.toString(16).padStart(12, '0')}`;
        const v: Version = method === 'DELETE'
            ? { ...existing!, revision: revisionToken(next), change: this.entry(next), deleted: true }
            : this.buildVersion(group, newKey, next, input!, existing);
        // No state is changed before all checks finish.
        if (method === 'POST') this.nextKey++;
        group.versions.push(v);
        group.history.push({ ...this.entry(next), subject: 'expense', kind: method === 'POST' ? 'create' : method === 'PUT' ? 'update' : 'delete', expense: { key: v.key, name: v.name, payerId: v.payerId, totalAmountMinor: v.totalAmountMinor } });
        group.head = next;
        if (this.loseNextMutationResponse) { this.loseNextMutationResponse = false; throw new Error('Simulated lost committed response'); }
        return json({ groupId, key: v.key, revision: v.revision }, method === 'POST' ? 201 : 200);
    }
    private requireActive(group: Group, actorId: string): void {
        const status = group.actors.get(actorId);
        if (!status) reject(409, 'finance_actor_not_ready');
        if (status !== 'active') reject(409, 'finance_actor_inactive');
    }
    private buildVersion(group: Group, key: string, next: bigint, input: Record<string, unknown>, existing?: Version): Version {
        if (typeof input.name !== 'string' || (input.description !== null && typeof input.description !== 'string') || 'payerId' in input ||
            Object.keys(validateExpenseMetadata(input.name, input.description)).length > 0) return invalid();
        const total = amount(input.totalAmountMinor);
        let ids: string[];
        let configuration: SplitConfiguration;
        if (input.splitStrategy === 'equal') {
            ids = array(input.participantIds).map(uuid);
            configuration = { strategy: 'equal' };
        } else if (input.splitStrategy === 'fixed') {
            const allocations = array(input.allocations).map(raw => { const a = object(raw); return { participantId: uuid(a.participantId), amount: amount(a.amountMinor) }; });
            ids = allocations.map(a => a.participantId);
            configuration = { strategy: 'fixed', allocations };
        } else return invalid();
        const result = calculateSplit(total, ids, configuration);
        if (!result.ok) return invalid();
        const previous = new Map(existing?.allocations.map(a => [a.participantId, a.amountMinor]));
        for (const id of ids) {
            if (!previous.has(id)) this.requireActive(group, id);
            else if (!group.actors.has(id)) reject(409, 'finance_actor_not_ready');
        }
        const sameSplit = existing && existing.totalAmountMinor === Number(total.amountMinor) && existing.splitStrategy === configuration.strategy &&
            previous.size === ids.length && ids.every(id => previous.has(id)) && (configuration.strategy === 'equal' || result.allocations.every(a => previous.get(a.participantId) === Number(a.amount.amountMinor)));
        const allocations = sameSplit ? existing.allocations : result.allocations.map(a => ({ participantId: a.participantId, amountMinor: Number(a.amount.amountMinor) }));
        return { key, revision: revisionToken(next), change: this.entry(next), payerId: this.callerId, name: stripJavaWhitespace(input.name), description: input.description === null ? null : stripJavaWhitespace(input.description) || null,
            totalAmountMinor: Number(total.amountMinor), splitStrategy: configuration.strategy, participantCount: ids.length, allocations, deleted: false };
    }
}
