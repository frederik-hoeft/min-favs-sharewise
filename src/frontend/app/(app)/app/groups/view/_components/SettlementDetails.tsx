'use client';
import { writeEligibility } from '@/core/finance/financial-capabilities';
import { Alert, Anchor, Card, Divider, Group, Stack, Text, Title } from '@mantine/core';
import { ArrowLeftIcon } from '@phosphor-icons/react';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useCallback, useMemo, useState } from 'react';
import { useGroupAdmissionRevalidation, useGroupDraftGuard } from '../../_components/group-workspace-context';
import { useFinanceApi } from '@/app/use-finance-api';
import type { ChangeMetadata, SettlementDetail } from '@/core/finance/models';
import { isFinanceEligibilityProblem, type FinanceProblem } from '@/core/finance/finance-problems';
import { SettlementActions } from './SettlementActions';
import { financeSectionHref, historyHref, parseEntityHistory } from '@/lib/navigation/group-routes';
import { FinanceIdentity, FinanceIdentityReference, useFinanceIdentities, type FinanceIdentities } from './FinanceIdentity';
import { useFinanceCaller, useFinancialReadContext } from './finance-context';
import { FinanceFailure, FinanceLoading, WriteEligibilityNotice } from './FinanceResourceState';
import { useFinanceResource } from './use-finance-resource';
import styles from './finance.module.scss';
import { FinancialTimestamp } from './FinancialTimestamp';
import { JournalTimeline } from './JournalTimeline';
import { useFinancialInteraction, type FinancialInteraction } from './financial-interaction';

export function SettlementDetails() {
    const selection = parseEntityHistory(useSearchParams());
    const key = selection?.subject === 'settlement' ? selection.key : undefined;
    const context = useFinancialReadContext();
    return <Stack gap="md">
        <Anchor component={Link} href={financeSectionHref('settlements', context.groupId, context.maxRevision)} size="sm"><Group gap="xs" wrap="nowrap"><ArrowLeftIcon aria-hidden />Back to settlements</Group></Anchor>
        {key ? <DetailResource key={key} settlementKey={key} /> : <FinanceFailure problem={{ kind: 'finance_settlement_not_found' }} onRetry={() => {}} />}
    </Stack>;
}
function DetailResource({ settlementKey }: { settlementKey: string }) {
    const context = useFinancialReadContext();
    const api = useFinanceApi();
    const load = useCallback((signal: AbortSignal) => api.getSettlement(context, settlementKey, signal), [api, context, settlementKey]);
    const resource = useFinanceResource(load);
    const revalidate = useGroupAdmissionRevalidation();
    const interaction = useFinancialInteraction();
    useGroupDraftGuard(false, interaction.held);
    const [denied, setDenied] = useState(false);
    const [removalNotice, setRemovalNotice] = useState<string>();
    const [partyDenied, setPartyDenied] = useState(false);
    async function removalFailure(problem: FinanceProblem) {
        if (problem.kind === 'denied') { setDenied(true); revalidate(); return; }
        if (problem.kind === 'finance_settlement_party_required') setPartyDenied(true);
        setRemovalNotice(problem.kind === 'finance_settlement_version_conflict' ? 'The settlement changed. Review its current version and confirm removal again if appropriate.'
            : problem.kind === 'finance_settlement_not_found' ? 'The settlement is no longer available.'
            : problem.kind === 'finance_settlement_party_required' ? 'Only a party to the transfer can remove this settlement.'
            : isFinanceEligibilityProblem(problem) ? 'Financial eligibility changed. Current state has been requested.'
            : 'The removal outcome is unknown. Current state has been requested; review it before confirming another removal.');
        await resource.reload();
    }
    if (denied) return <FinanceFailure problem={{ kind: 'denied' }} onRetry={() => {}} />;
    if (resource.state.status === 'loading') return <FinanceLoading label="Loading settlement…" />;
    if (resource.state.status === 'failed') return <Stack>{resource.state.problem.kind !== 'denied' && removalNotice && <Alert role="alert">{removalNotice}</Alert>}<FinanceFailure problem={resource.state.problem} onRetry={() => void resource.reload()} />{resource.state.problem.kind === 'finance_settlement_not_found' && <Anchor component={Link} href={historyHref(context.groupId, context.maxRevision, { subject: 'settlement', key: settlementKey })}>View settlement history</Anchor>}</Stack>;
    return <Stack gap="sm">{removalNotice && <Alert role="alert">{removalNotice}</Alert>}<DetailContent data={resource.state.data} reload={() => void resource.reload()} interaction={interaction} onRemovalFailure={removalFailure} partyDenied={partyDenied} /></Stack>;
}
function DetailContent({ data, reload, interaction, onRemovalFailure, partyDenied }: { data: SettlementDetail; reload: () => void; interaction: FinancialInteraction; onRemovalFailure: (problem: FinanceProblem) => Promise<void>; partyDenied: boolean }) {
    const { settlement, actors } = data;
    const context = useFinancialReadContext();
    const caller = useFinanceCaller();
    const identities = useFinanceIdentities(actors.map(actor => actor.userId), caller);
    const status = new Map(actors.map(actor => [actor.userId, actor.status]));
    const eligibility = writeEligibility(context, data.state, actors, caller, 'settlement');
    const api = useFinanceApi();
    const historyContext = useMemo(() => ({ groupId: data.groupId, maxRevision: data.revision }), [data.groupId, data.revision]);
    const loadHistory = useCallback((signal: AbortSignal) => api.getSettlementHistory(historyContext, settlement.key, signal), [api, historyContext, settlement.key]);
    const history = useFinanceResource(loadHistory);
    if (history.state.status === 'failed' && history.state.problem.kind === 'denied') return <FinanceFailure problem={history.state.problem} onRetry={() => {}} />;
    const creation = history.state.status === 'ready' ? history.state.data.items.find(entry => entry.kind === 'create') : undefined;
    return <Stack gap="md">
        <WriteEligibilityNotice eligibility={eligibility} onRetry={reload} />
        <Card padding="lg"><Stack gap="md">
            <Group justify="space-between" align="flex-start"><Title order={2}>Settlement</Title>{!partyDenied && eligibility === 'eligible' && (caller === settlement.senderId || caller === settlement.recipientId) && <SettlementActions interaction={interaction} data={data} onFailure={onRemovalFailure} />}</Group>
            <Title order={3} size="h2" className={styles.amount}>{settlement.amount.toString()}</Title>
            <Group align="flex-start" wrap="wrap"><Stack gap="xs" className={styles.identity}><Text c="dimmed" size="sm">Sender</Text><FinanceIdentity userId={settlement.senderId} identities={identities} status={status.get(settlement.senderId)} wrapName /></Stack><Stack gap="xs" className={styles.identity}><Text c="dimmed" size="sm">Recipient</Text><FinanceIdentity userId={settlement.recipientId} identities={identities} status={status.get(settlement.recipientId)} wrapName /></Stack></Group>
            <Divider />
            {creation && <ProvenanceRow label="Reported by" change={creation} identities={identities} former={status.get(creation.actorId) === 'inactive'} />}
            <ProvenanceRow label="Last modified by" change={settlement.change} identities={identities} former={status.get(settlement.change.actorId) === 'inactive'} />
            <Text size="sm" c="dimmed">Settlement version: revision {settlement.change.revision.toDecimalString()}</Text>
        </Stack></Card>
        <Stack gap="sm"><Title order={3} size="h4">Settlement history</Title>
            {history.state.status === 'loading' ? <FinanceLoading label="Loading settlement history…" /> : history.state.status === 'failed' ? <FinanceFailure problem={history.state.problem} onRetry={() => void history.reload()} /> : <JournalTimeline data={history.state.data} entity />}
        </Stack>
    </Stack>;
}

function ProvenanceRow({ label, change, identities, former }: { label: string; change: ChangeMetadata; identities: FinanceIdentities; former: boolean }) {
    return <Group justify="space-between" gap="xs" wrap="wrap">
        <Text component="div" size="sm" miw={0} flex="1 1 16rem"><Text component="span" inherit c="dimmed">{label}</Text>{' '}<FinanceIdentityReference userId={change.actorId} identities={identities} status={former ? 'inactive' : undefined} /></Text>
        <div className={styles.historyAmount}><FinancialTimestamp value={change.createdAt} /></div>
    </Group>;
}
