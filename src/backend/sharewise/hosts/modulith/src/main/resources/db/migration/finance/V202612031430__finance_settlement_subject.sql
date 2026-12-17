-- P5.1a: commit the enum addition before the next migration uses the new value.
ALTER TYPE finance.change_subject ADD VALUE 'settlement' BEFORE 'group';
