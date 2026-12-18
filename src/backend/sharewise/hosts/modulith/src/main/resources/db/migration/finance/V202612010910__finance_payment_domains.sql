-- P4.2: one shared upper bound for monetary constituents (expense totals, allocated shares and later
-- settlement amounts). The domains keep the int8 representation and inherit their lower bounds;
-- revisions, balances and other aggregates stay on the unbounded base domains.
CREATE DOMAIN finance.payment_minor0 AS finance.bignatural0
    CONSTRAINT finance_payment_minor0_max CHECK (VALUE <= 2147483647);
CREATE DOMAIN finance.payment_minor1 AS finance.bignatural1
    CONSTRAINT finance_payment_minor1_max CHECK (VALUE <= 2147483647);

REVOKE USAGE ON DOMAIN finance.payment_minor0, finance.payment_minor1 FROM PUBLIC;
GRANT USAGE ON DOMAIN finance.payment_minor0, finance.payment_minor1 TO sharewise_app;

-- Existing rows are checked, never converted: an amount above the bound fails the whole migration.
ALTER TABLE finance.expenses ALTER COLUMN total_amount_minor TYPE finance.payment_minor1;
ALTER TABLE finance.allocations ALTER COLUMN amount_minor TYPE finance.payment_minor0;
