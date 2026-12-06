'use client';
import { parseAmount } from '../amount-input';
import { Alert, Button, Card, Group, Select, Stack, Stepper, Text, Textarea, TextInput, Title } from '@mantine/core';
import { useEffect, useState, type ReactNode } from 'react';
import type { ActorRef, ExpenseDetail, ExpenseInput } from '@/core/finance/models';
import { EUR } from '@/core/finance/money';
import { sumAllocations } from '@/core/finance/splitting';
import { codePointCount, stripJavaWhitespace } from '@/lib/text-validation';
import { EXPENSE_DESCRIPTION_MAX_CODE_POINTS } from '@/core/finance/metadata-validation';
import { FinanceIdentity, useFinanceIdentities } from '../FinanceIdentity';
import { useGroupWorkspace, useGroupDraftGuard } from '../../../_components/group-workspace-context';
import { EqualSplitEditor, FixedSplitEditor, SplitTotals } from './SplitEditors';
import { ParticipantPicker } from './ParticipantPicker';
import { FinanceAllocationList } from '../FinanceAllocationList';
import { changeParticipants, eligibleParticipants, errorStep, previewDraft, validateDraft, type DraftErrors, type ExpenseDraft } from './expense-draft';
import styles from '../finance.module.scss';

export interface ExpenseFormProps {
    title: string;
    submitLabel: string;
    initial: ExpenseDraft;
    actors: readonly ActorRef[];
    payer: string;
    preceding?: ExpenseDetail;
    reconcileEpoch?: number;
    busy: boolean;
    submitting: boolean;
    blocked: boolean;
    recovery?: ReactNode;
    serverErrors?: DraftErrors;
    onDraftChange?: () => void;
    onSubmit: (input: ExpenseInput, draft: ExpenseDraft) => void;
    onCancel: () => void;
}

/** One local draft; editors receive only the frozen allocation constraints and their own inputs. */
export function ExpenseForm({ title, submitLabel, initial, actors, payer, preceding, reconcileEpoch = 0, busy, submitting, blocked, recovery, serverErrors, onDraftChange, onSubmit, onCancel }: ExpenseFormProps) {
    const [draft, setDraft] = useState(initial);
    const [step, setStep] = useState<0 | 1 | 2>(0);
    const [errors, setErrors] = useState<DraftErrors>({});
    const [serverState, setServerState] = useState(serverErrors);
    const [focus, setFocus] = useState<string>();
    const [seenEpoch, setSeenEpoch] = useState(reconcileEpoch);
    if (seenEpoch !== reconcileEpoch) {
        setSeenEpoch(reconcileEpoch); setStep(0); setErrors({}); setFocus("expense-step-heading");
    }
    const eligible = eligibleParticipants(actors, preceding);
    const workspace = useGroupWorkspace();
    const actorIds = new Set(actors.map(a => a.userId));
    const lag = workspace.members.some(member => !actorIds.has(member.userId));
    const identities = useFinanceIdentities([...actors.map(a => a.userId), ...draft.participantIds, payer], payer);
    const total = parseAmount(draft.total, true);
    const preview = previewDraft(draft, preceding);
    const dirty = JSON.stringify(draft) !== JSON.stringify(initial);
    const confirmLeave = useGroupDraftGuard(dirty, busy);
    // New server validation belongs to the submitted draft; never reapply after editing it.
    if (serverErrors !== serverState) {
        setServerState(serverErrors);
        if (serverErrors) {
            setErrors(serverErrors);
            setStep(errorStep(serverErrors));
            setFocus(firstErrorId(serverErrors));
        }
    }
    useEffect(() => {
        if (focus) document.getElementById(focus)?.focus();
    }, [focus, step]);
    function update(next: ExpenseDraft) {
        if (busy) return;
        setDraft(next); setErrors({}); setFocus(undefined); onDraftChange?.();
    }
    function go(next: 0 | 1 | 2) { setStep(next); setErrors({}); setFocus('expense-step-heading'); }
    function advance() {
        if (busy || blocked) return;
        const found = validateDraft(draft, eligible, step);
        if (Object.keys(found).length) { setErrors(found); setStep(errorStep(found)); setFocus(firstErrorId(found)); return; }
        if (step === 2) { if (preview) onSubmit(preview.input, draft); }
        else go(step === 0 ? 1 : 2);
    }
    const metadataLocked = busy || step === 2;
    const primaryDisabled = busy || blocked || (step > 0 && !preview);
    return <Stack gap="md">
        <Group justify="space-between" align="center" gap="sm"><Title order={2} size="h3">{title}</Title><Group gap="xs" wrap="nowrap" className={styles.formPayer}><Text c="dimmed" size="sm" className={styles.payerLabel}>Paid by</Text><FinanceIdentity userId={payer} identities={identities} distinguish /></Group></Group>
        {recovery}
        <form className={styles.expenseFormLayout} noValidate onSubmit={event => event.preventDefault()} aria-busy={busy}>
            <Stack gap="md">
                {errors.form && <Alert role="alert" color="red" id="expense-form-error" tabIndex={-1}>{errors.form}</Alert>}
                <div className={styles.expenseFormColumns}>
                    <Stack gap="md">
                        <div className={styles.expenseFields}>
                            <TextInput id="expense-name" label="Name" required value={draft.name} readOnly={metadataLocked} error={errors.name} autoComplete="off" onChange={e => update({ ...draft, name: e.currentTarget.value })} />
                            <TextInput id="expense-total" label={`Total amount (${EUR.code})`} placeholder="0.00" aria-description="Use digits, a decimal point and optional comma thousands separators." inputMode="decimal" rightSection={EUR.symbol} rightSectionPointerEvents="none" required value={draft.total} readOnly={busy || step !== 0} error={errors.total} onChange={e => update({ ...draft, total: e.currentTarget.value })} />
                        </div>
                        <Textarea id="expense-description" label="Note" description={`Optional. ${codePointCount(stripJavaWhitespace(draft.description))} of ${EXPENSE_DESCRIPTION_MAX_CODE_POINTS} characters.`} autosize minRows={2} maxRows={12} classNames={{ input: styles.expenseNoteInput }} value={draft.description} readOnly={metadataLocked} error={errors.description} onChange={e => update({ ...draft, description: e.currentTarget.value })} />
                    </Stack>
                    <Card component="section" aria-labelledby="expense-split-heading" padding="lg" radius="md" miw={0}><Stack gap="md">
                        <Title id="expense-split-heading" order={3} size="h4">Split expense</Title>
                        <Stepper active={step} allowNextStepsSelect={false} onStepClick={index => { if (!busy && !blocked && index < step && (index === 0 || index === 1)) go(index); }} size="sm" labelPosition="bottom" wrap={false} classNames={{ steps: styles.wizardSteps, stepLabel: styles.wizardLabel }}>
                            <Stepper.Step label="Participants" allowStepSelect={!busy && !blocked && step > 0} />
                            <Stepper.Step label="Configure split" allowStepSelect={!busy && !blocked && step > 1} />
                            <Stepper.Step label="Review" allowStepSelect={false} />
                        </Stepper>
                        <Title id="expense-step-heading" order={3} size="h4" tabIndex={-1}>{['Select participants', 'Configure split', 'Review expense'][step]}</Title>
                        {step === 0 ? <Stack gap="sm">
                            {lag && <Alert variant="light">Some organizational members are not yet available as financial actors.</Alert>}
                            <ParticipantPicker actors={eligible} selected={draft.participantIds} identities={identities} disabled={busy} error={errors.participants} onChange={ids => update(changeParticipants(draft, ids))} />
                        </Stack> : step === 1 ? <Stack gap="sm">
                            <Select id="expense-strategy" label="Split strategy" allowDeselect={false} value={draft.strategy} disabled={busy} error={errors.strategy} data={[{ value: 'equal', label: 'Equal split' }, { value: 'fixed', label: 'Fixed amounts' }]} onChange={value => { if (value === 'equal' || value === 'fixed') update({ ...draft, strategy: value }); }} />
                            {total && (draft.strategy === 'equal' ? <EqualSplitEditor total={total} allocations={preview?.allocations ?? []} actors={actors} identities={identities} /> : <FixedSplitEditor total={total} ids={draft.participantIds} values={draft.fixed} actors={actors} identities={identities} errors={errors.shares} disabled={busy} onChange={(id, value) => update({ ...draft, fixed: { ...draft.fixed, [id]: value } })} />)}
                            {errors.split && <Alert id="expense-split-error" tabIndex={-1} role="alert" color="red">{errors.split}</Alert>}
                        </Stack> : <Stack gap="sm">
                            <Group justify="space-between"><Text c="dimmed">Split strategy</Text><Text fw={600}>{draft.strategy === 'equal' ? 'Equal split' : 'Fixed amounts'}</Text></Group>
                            {preview && <><FinanceAllocationList distinguish label="Allocation preview" allocations={preview.allocations} actors={actors} identities={identities} /><SplitTotals total={preview.input.total} allocated={sumAllocations(preview.allocations, preview.input.total.currency)} /></>}
                            <Text size="sm" c="dimmed">Review the expense before submitting. The committed allocations are confirmed by Finance.</Text>
                        </Stack>}
                        <Group justify="space-between" wrap="wrap" gap="xs">
                            <Button type="button" variant="subtle" disabled={busy} onClick={() => { if (confirmLeave()) onCancel(); }}>Cancel</Button>
                            <Group gap="xs"><Button type="button" variant="default" disabled={busy || step === 0} onClick={() => go(step === 2 ? 1 : 0)}>Back</Button>
                                <Button type="button" disabled={primaryDisabled} loading={submitting} onClick={advance}>{step === 2 ? submitLabel : 'Next'}</Button></Group>
                        </Group>
                    </Stack></Card>
                </div>
            </Stack>
        </form>
    </Stack>;
}
function firstErrorId(errors: DraftErrors): string {
    if (errors.name) return 'expense-name'; if (errors.description) return 'expense-description'; if (errors.total) return 'expense-total'; if (errors.participants) return 'expense-participants';
    if (errors.strategy) return 'expense-strategy'; if (errors.shares) return `expense-share-${Object.keys(errors.shares)[0]}`;
    if (errors.split) return 'expense-split-error'; return 'expense-form-error';
}
