-- P5.1a: immutable Settlement versions and exact journal references.
-- Cross-version invariants and atomic journal append belong to the shared write protocol.
CREATE TABLE finance.settlements (
    group_id uuid NOT NULL,
    key uuid NOT NULL,
    revision finance.bignatural1 NOT NULL,
    sender_id uuid NOT NULL,
    recipient_id uuid NOT NULL,
    amount_minor finance.payment_minor1 NOT NULL,
    deleted boolean NOT NULL DEFAULT false,
    PRIMARY KEY (group_id, key, revision),
    CONSTRAINT finance_settlements_group_revision_unique UNIQUE (group_id, revision),
    FOREIGN KEY (group_id) REFERENCES finance.groups (id),
    FOREIGN KEY (group_id, sender_id) REFERENCES finance.actors (group_id, user_id),
    FOREIGN KEY (group_id, recipient_id) REFERENCES finance.actors (group_id, user_id),
    CONSTRAINT finance_settlements_distinct_parties_check CHECK (sender_id <> recipient_id)
);

REVOKE UPDATE, DELETE ON TABLE finance.settlements FROM sharewise_app;

-- Positive subject branches with explicit NULL guards preserve fail-closed payload checks.
ALTER TABLE finance.change_records
    ADD COLUMN settlement_key uuid,
    ADD FOREIGN KEY (group_id, settlement_key, revision)
        REFERENCES finance.settlements (group_id, key, revision) MATCH SIMPLE,
    DROP CONSTRAINT finance_change_records_subject_payload_check,
    DROP CONSTRAINT finance_change_records_subject_kind_check,
    ADD CONSTRAINT finance_change_records_subject_payload_check CHECK (
        (subject = 'expense' AND expense_key IS NOT NULL
            AND settlement_key IS NULL AND new_state IS NULL)
        OR (subject = 'settlement' AND expense_key IS NULL
            AND settlement_key IS NOT NULL AND new_state IS NULL)
        OR (subject = 'group' AND expense_key IS NULL
            AND settlement_key IS NULL AND new_state IS NOT NULL
            AND new_state IN ('open', 'closed', 'archived'))
    ),
    ADD CONSTRAINT finance_change_records_subject_kind_check CHECK (
        subject IN ('expense', 'settlement')
        OR (subject = 'group' AND kind = 'update')
    );
