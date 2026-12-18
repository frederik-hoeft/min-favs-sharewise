-- P4.1a: immutable expense history, allocations and the group-local change journal.
-- The schema enforces row-local and referential invariants. Cross-row invariants (at least one
-- allocation per version, shares summing to the total, exactly one journal entry per version with
-- `delete` iff `deleted`, key lifecycle and allocated revisions) belong to the shared P4.1b write
-- operation under the P3 root lock; see the Phase 4 foundation.

CREATE TYPE finance.split_strategy AS ENUM ('equal', 'fixed');
CREATE TYPE finance.change_subject AS ENUM ('expense', 'group');
CREATE TYPE finance.change_kind AS ENUM ('create', 'update', 'delete');

REVOKE USAGE ON TYPE finance.split_strategy, finance.change_subject, finance.change_kind FROM PUBLIC;
GRANT USAGE ON TYPE finance.split_strategy, finance.change_subject, finance.change_kind TO sharewise_app;

-- One row per immutable Expense version; corrections and deletions add versions under the same key.
CREATE TABLE finance.expenses (
    group_id uuid NOT NULL,
    key uuid NOT NULL,
    revision finance.bignatural1 NOT NULL,
    payer_id uuid NOT NULL,
    name varchar(128) NOT NULL,
    description varchar(1024),
    total_amount_minor finance.bignatural1 NOT NULL,
    split_strategy finance.split_strategy NOT NULL,
    deleted boolean NOT NULL DEFAULT false,
    PRIMARY KEY (group_id, key, revision),
    CONSTRAINT finance_expenses_group_revision_unique UNIQUE (group_id, revision),
    FOREIGN KEY (group_id) REFERENCES finance.groups (id),
    FOREIGN KEY (group_id, payer_id) REFERENCES finance.actors (group_id, user_id),
    CONSTRAINT finance_expenses_name_not_blank CHECK (length(btrim(name)) > 0)
);

-- Complete participant shares of one Expense version; a share of zero is a valid participant.
CREATE TABLE finance.allocations (
    group_id uuid NOT NULL,
    expense_key uuid NOT NULL,
    expense_revision finance.bignatural1 NOT NULL,
    participant_id uuid NOT NULL,
    amount_minor finance.bignatural0 NOT NULL,
    PRIMARY KEY (group_id, expense_key, expense_revision, participant_id),
    FOREIGN KEY (group_id, expense_key, expense_revision)
        REFERENCES finance.expenses (group_id, key, revision),
    FOREIGN KEY (group_id, participant_id) REFERENCES finance.actors (group_id, user_id)
);

-- Group-local journal: one entry per financial revision. Group entries carry no expense reference,
-- so the composite expense FK uses MATCH SIMPLE and is not checked while expense_key is NULL.
CREATE TABLE finance.change_records (
    group_id uuid NOT NULL,
    revision finance.bignatural1 NOT NULL,
    subject finance.change_subject NOT NULL,
    kind finance.change_kind NOT NULL,
    actor_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expense_key uuid,
    new_state finance.group_state,
    PRIMARY KEY (group_id, revision),
    FOREIGN KEY (group_id) REFERENCES finance.groups (id),
    FOREIGN KEY (group_id, actor_id) REFERENCES finance.actors (group_id, user_id),
    FOREIGN KEY (group_id, expense_key, revision)
        REFERENCES finance.expenses (group_id, key, revision) MATCH SIMPLE,
    -- Positive branches only, with explicit IS NOT NULL guards: every invalid combination is FALSE,
    -- never NULL (which a CHECK would accept), and unknown future subjects fail closed.
    CONSTRAINT finance_change_records_subject_payload_check CHECK (
        (subject = 'expense' AND expense_key IS NOT NULL AND new_state IS NULL)
        OR (subject = 'group' AND expense_key IS NULL AND new_state IS NOT NULL
            AND new_state IN ('open', 'closed', 'archived'))
    ),
    CONSTRAINT finance_change_records_subject_kind_check CHECK (
        subject = 'expense' OR (subject = 'group' AND kind = 'update')
    )
);

-- Append-only history for the runtime role: no in-place updates or deletions of financial history.
REVOKE UPDATE, DELETE ON TABLE finance.expenses, finance.allocations, finance.change_records FROM sharewise_app;
