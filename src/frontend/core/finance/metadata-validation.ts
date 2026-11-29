import { codePointCount, hasControlCharacter, stripJavaWhitespace } from '@/lib/text-validation';

export const EXPENSE_NAME_MAX_CODE_POINTS = 128;
export const EXPENSE_DESCRIPTION_MAX_CODE_POINTS = 1024;
export type ExpenseMetadataErrors = Partial<Record<'name' | 'description', 'required' | 'too_long' | 'control_character' | 'unsupported_character'>>;

/** Lightweight input hints, not the authoritative Unicode allowlist. The backend validates raw text and normalizes it. */
export function validateExpenseMetadata(name: string, description: string | null): ExpenseMetadataErrors {
    const errors: ExpenseMetadataErrors = {};
    const normalizedName = stripJavaWhitespace(name);
    if (!normalizedName) errors.name = 'required';
    else if (codePointCount(normalizedName) > EXPENSE_NAME_MAX_CODE_POINTS) errors.name = 'too_long';
    else if (hasControlCharacter(name, false)) errors.name = 'control_character';
    else if (!/[\p{L}\p{N}]/u.test(normalizedName)) errors.name = 'unsupported_character';
    if (description !== null) {
        if (codePointCount(stripJavaWhitespace(description)) > EXPENSE_DESCRIPTION_MAX_CODE_POINTS) errors.description = 'too_long';
        else if (hasControlCharacter(description, true)) errors.description = 'control_character';
    }
    return errors;
}
