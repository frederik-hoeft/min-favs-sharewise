'use client';
import { Alert, Anchor, Button, Card, Group, Radio, Stack, Text, TextInput, Title } from '@mantine/core';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { useCallback, useState } from 'react';
import { useFinanceApi } from '@/app/use-finance-api';
import { classifyFinanceProblem, isFinanceEligibilityProblem } from '@/core/finance/finance-problems';
import { writeEligibility } from '@/core/finance/financial-capabilities';
import type { ActorList, SettlementDetail, SettlementList } from '@/core/finance/models';
import { financeSectionHref, parseEntityHistory, settlementDetailHref } from '@/lib/navigation/group-routes';
import { useGroupAdmissionRevalidation, useGroupDraftGuard } from '../../../_components/group-workspace-context';
import { useFinanceCaller, useFinancialReadContext } from '../finance-context';
import { FinanceActorSelect } from '../FinanceActorSelect';
import { FinanceIdentity, useFinanceIdentities } from '../FinanceIdentity';
import { FinanceFailure, FinanceLoading, WriteEligibilityNotice } from '../FinanceResourceState';
import { SettlementRecords } from '../SettlementLedger';
import { useFinanceResource } from '../use-finance-resource';
import { useFinancialEntityWrite } from '../use-financial-entity-write';
import { parseAmount, TOTAL_AMOUNT_ERROR } from '../amount-input';

interface Source { actors: ActorList; detail?: SettlementDetail }
function useSourceLoader(key?: string) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    return useCallback(async (signal: AbortSignal): Promise<Source> => {
        const detail = key ? await api.getSettlement(context, key, signal) : undefined;
        signal.throwIfAborted();
        return { detail, actors: await api.listActors(context.groupId, signal) };
    }, [api, context, key]);
}
function isParty(detail: SettlementDetail | undefined, caller: string | undefined) {
    return !detail || caller === detail.settlement.senderId || caller === detail.settlement.recipientId;
}
function eligibilityState(source: Source) {
    return source.detail?.state === 'archived' ? 'archived' : source.actors.state;
}
export function CreateSettlement() { return <EditorResource />; }
export function CorrectSettlement() {
    const selection = parseEntityHistory(useSearchParams());
    return selection?.subject === 'settlement' ? <EditorResource key={selection.key} settlementKey={selection.key} /> : <FinanceFailure problem={{ kind: 'finance_settlement_not_found' }} onRetry={() => {}} />;
}
function EditorResource({ settlementKey }: { settlementKey?: string }) {
    const [denied, setDenied] = useState(false);
    const revalidate = useGroupAdmissionRevalidation();
    // Denial disposes the complete protected resource and draft, including its
    // navigation guard and any dependent recovery reads.
    if (denied) return <FinanceFailure problem={{ kind: 'denied' }} onRetry={() => {}} />;
    return <EditorAdmission settlementKey={settlementKey} onDenial={() => { setDenied(true); revalidate(); }} />;
}
function EditorAdmission({ settlementKey, onDenial }: { settlementKey?: string; onDenial: () => void }) {
    const load = useSourceLoader(settlementKey);
    const resource = useFinanceResource(load);
    const caller = useFinanceCaller();
    const context = useFinancialReadContext();
    const back = settlementKey ? settlementDetailHref(context.groupId, settlementKey) : financeSectionHref('settlements', context.groupId);
    if (resource.state.status === 'loading') return <FinanceLoading label={settlementKey ? 'Loading settlement for correction…' : 'Loading financial actors…'} />;
    if (resource.state.status === 'failed') return <Stack><FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} /><Anchor component={Link} href={back}>Back to settlements</Anchor></Stack>;
    const source = resource.state.data;
    const eligibility = writeEligibility(context, eligibilityState(source), source.actors.items, caller, 'settlement');
    if (eligibility !== 'eligible' || !caller || !isParty(source.detail, caller)) return <Stack><Title order={2}>{settlementKey ? 'Correct settlement' : 'Record settlement'}</Title>
        {!isParty(source.detail, caller) ? <Alert role="alert">Only a party to the transfer can correct this settlement.</Alert> : <WriteEligibilityNotice eligibility={eligibility} onRetry={() => void resource.reload()} />}
        <Anchor component={Link} href={back}>Back to settlements</Anchor></Stack>;
    return <Editor initialSource={source} caller={caller} onDenial={onDenial} />;
}

type FieldErrors = { amount?: string; partner?: string; form?: string };
type Recovery = { kind: 'unknown' | 'conflict' | 'eligibility' | 'blocked'; message: string; latest?: Source; ledger?: SettlementList };
function Editor({ initialSource, caller, onDenial }: { initialSource: Source; caller: string; onDenial: () => void }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const router = useRouter();
    const [source, setSource] = useState(initialSource);
    const detail = source.detail;
    const settlement = detail?.settlement;
    const [direction, setDirection] = useState('sent');
    const [partner, setPartner] = useState<string | null>(null);
    const [amount, setAmount] = useState(settlement?.amount.toInput() ?? '');
    const [attempted, setAttempted] = useState(false);
    const [serverErrors, setServerErrors] = useState<FieldErrors>();
    const [recovery, setRecovery] = useState<Recovery>();
    const write = useFinancialEntityWrite('settlement');
    const load = useSourceLoader(settlement?.key);
    const eligibility = writeEligibility(context, eligibilityState(source), source.actors.items, caller, 'settlement');
    const choices = source.actors.items.filter(actor => actor.userId !== caller).sort((a, b) => Number(a.status === 'inactive') - Number(b.status === 'inactive'));
    const identities = useFinanceIdentities(source.actors.items.map(actor => actor.userId), caller);
    const status = new Map(source.actors.items.map(actor => [actor.userId, actor.status]));
    const parsedAmount = parseAmount(amount, true);
    const validPartner = partner !== null && choices.some(actor => actor.userId === partner);
    const busy = write.operation.pending !== null || write.navigating;
    const dirty = settlement ? amount !== settlement.amount.toInput() : amount !== '' || partner !== null || direction !== 'sent';
    const mayLeave = useGroupDraftGuard(dirty && !write.navigating, busy, 'Discard unsaved settlement changes?');
    const back = settlement ? settlementDetailHref(context.groupId, settlement.key) : financeSectionHref('settlements', context.groupId);
    function refresh(kind: Recovery['kind']) {
        write.startRecoveryRead(async signal => {
            const latest = await load(signal);
            signal.throwIfAborted();
            const ledger = !settlement && kind === 'unknown' ? await api.listSettlements(context, signal) : undefined;
            return { latest, ledger };
        }, outcome => {
            if (outcome.status === 'rejected') {
                const problem = classifyFinanceProblem(outcome.error);
                if (problem.kind === 'denied') onDenial();
                else if (problem.kind === 'finance_settlement_not_found') setRecovery({ kind: 'blocked', message: 'This settlement no longer exists in the current ledger.' });
                else setRecovery({ kind, message: 'Current financial state could not be loaded. Refresh before continuing.' });
                return;
            }
            const { latest, ledger } = outcome.value;
            const next = latest.detail?.settlement;
            if (!isParty(latest.detail, caller) || (settlement && (!next || next.senderId !== settlement.senderId || next.recipientId !== settlement.recipientId))) {
                setRecovery({ kind: 'blocked', message: 'The current transfer parties no longer match. This draft cannot be submitted.' }); return;
            }
            if (kind === 'unknown' || kind === 'conflict' || (settlement && next?.change.revision.value !== settlement.change.revision.value)) {
                setRecovery({ kind: kind === 'unknown' ? 'unknown' : 'conflict', message: 'Review the current committed state before deciding how to continue. Your draft has not been submitted again.', latest, ledger });
            } else { setSource(latest); setRecovery(undefined); }
        });
    }
    function accept(latest: Source, discard: boolean) {
        setSource(latest); setRecovery(undefined); setServerErrors(undefined); setAttempted(false);
        if (discard) { setAmount(latest.detail?.settlement.amount.toInput() ?? ''); setPartner(null); setDirection('sent'); }
    }
    function submit() {
        if (busy || write.completed.current || recovery || eligibility !== 'eligible' || !isParty(detail, caller)) return;
        setAttempted(true); setServerErrors(undefined);
        if (!parsedAmount || (!settlement && !validPartner)) return;
        write.operation.start('submit', () => settlement
            ? api.correctSettlement(context.groupId, settlement.key, { amount: parsedAmount, expectedRevision: settlement.change.revision })
            : api.createSettlement(context.groupId, { senderId: direction === 'sent' ? caller : partner!, recipientId: direction === 'sent' ? partner! : caller, amount: parsedAmount }), outcome => {
            if (outcome.status === 'fulfilled') { write.commit(outcome.value, settlement ? 'corrected' : 'created'); return; }
            const problem = classifyFinanceProblem(outcome.error);
            if (problem.kind === 'denied') onDenial();
            else if (problem.kind === 'invalid') {
                const errors: FieldErrors = {};
                const partnerField = direction === 'sent' ? 'recipientId' : 'senderId';
                for (const field of problem.error.fieldErrors) {
                    if (field.field === 'amountMinor') errors.amount ??= field.message;
                    else if (!settlement && field.field === partnerField) errors.partner ??= field.message;
                    else errors.form = 'The provider rejected the transfer details. Review the parties and amount.';
                }
                if (!Object.keys(errors).length) errors.form = 'The provider rejected the transfer details. Review the parties and amount.';
                setServerErrors(errors);
            }
            else if (problem.kind === 'finance_settlement_version_conflict') setRecovery({ kind: 'conflict', message: 'Another change was committed to this settlement. Reload its current version.' });
            else if (problem.kind === 'finance_settlement_not_found' || problem.kind === 'finance_settlement_party_required') setRecovery({ kind: 'blocked', message: 'This settlement is unavailable for correction.' });
            else if (isFinanceEligibilityProblem(problem)) setRecovery({ kind: 'eligibility', message: 'Financial eligibility changed. Refresh current financial state.' });
            else setRecovery({ kind: 'unknown', message: 'The outcome is unknown. Refresh current financial state and review before deciding whether to submit again.' });
        });
    }
    const disabled = busy || !!recovery || eligibility !== 'eligible';
    return <Stack gap="md"><Title order={2}>{settlement ? 'Correct settlement' : 'Record settlement'}</Title>
        <WriteEligibilityNotice eligibility={eligibility} onRetry={() => refresh('eligibility')} />
        {recovery && <Alert role="alert" title={recovery.kind === 'unknown' ? 'Settlement outcome unknown' : recovery.kind === 'conflict' ? 'Settlement version conflict' : 'Settlement unavailable'}><Stack gap="sm"><Text size="sm">{recovery.message}</Text>
            {recovery.latest ? <>
                {recovery.latest.detail && <Text size="sm">Original amount: {settlement?.amount.toString()} (revision {settlement?.change.revision.toDecimalString()}). Current amount: {recovery.latest.detail.settlement.amount.toString()} (revision {recovery.latest.detail.settlement.change.revision.toDecimalString()}).</Text>}
                {recovery.ledger && <SettlementRecords distinguish data={recovery.ledger} />}
                <Group><Button variant="outline" disabled={busy} onClick={() => accept(recovery.latest!, false)}>{settlement ? 'Rebase my draft' : 'I reviewed the ledger'}</Button><Button type="button" variant="default" disabled={busy} onClick={() => accept(recovery.latest!, true)}>Discard draft</Button></Group>
            </> : recovery.kind !== 'blocked' && <Button variant="default" loading={write.operation.pending === 'reload'} onClick={() => refresh(recovery.kind)}>Refresh current financial state</Button>}
        </Stack></Alert>}
        <Card padding="lg"><form noValidate onSubmit={event => event.preventDefault()} aria-busy={busy}><Stack gap="md">
            {settlement ? <Group align="flex-start" grow wrap="wrap"><Stack gap="xs"><Text c="dimmed" size="sm">Sender</Text><FinanceIdentity userId={settlement.senderId} identities={identities} status={status.get(settlement.senderId)} wrapName distinguish /></Stack><Stack gap="xs"><Text c="dimmed" size="sm">Recipient</Text><FinanceIdentity userId={settlement.recipientId} identities={identities} status={status.get(settlement.recipientId)} wrapName distinguish /></Stack></Group>
                : <><Radio.Group label="Transfer direction" value={direction} onChange={value => { setDirection(value); setServerErrors(undefined); }}><Stack gap="xs" mt="xs"><Radio value="sent" label="I sent money" disabled={disabled} /><Radio value="received" label="I received money" disabled={disabled} /></Stack></Radio.Group>
                <FinanceActorSelect actors={choices} identities={identities} id="settlement-counterparty" label={direction === 'sent' ? 'Recipient' : 'Sender'} value={partner} disabled={disabled} error={serverErrors?.partner ?? (attempted && !validPartner ? 'Select a different participant.' : undefined)} onChange={value => { setPartner(value); setServerErrors(undefined); }} /></>}
            <TextInput label="Amount (€)" inputMode="decimal" required value={amount} disabled={disabled} error={serverErrors?.amount ?? (attempted && !parsedAmount ? TOTAL_AMOUNT_ERROR : undefined)} onChange={event => { setAmount(event.currentTarget.value); setServerErrors(undefined); }} />
            <Text c="dimmed" size="sm">Record a transfer that took place outside ShareWise. This does not initiate a payment.</Text>
            {serverErrors?.form && <Alert role="alert">{serverErrors.form}</Alert>}
            <Group justify="flex-end"><Button type="button" variant="default" disabled={busy} onClick={() => { if (mayLeave()) router.push(back); }}>Cancel</Button><Button type="button" onClick={submit} disabled={disabled} loading={write.operation.pending === 'submit'}>{settlement ? 'Save correction' : 'Record settlement'}</Button></Group>
        </Stack></form></Card>
    </Stack>;
}
