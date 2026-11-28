import { codePointCount, hasControlCharacter, stripJavaWhitespace } from '@/lib/text-validation';

export const EXPENSE_NAME_MAX_CODE_POINTS = 128;
export const EXPENSE_DESCRIPTION_MAX_CODE_POINTS = 1024;
export type ExpenseMetadataErrors = Partial<Record<'name' | 'description', 'required' | 'too_long' | 'control_character'>>;

/** Local hints use the same text rules as Group metadata. The provider remains authoritative. */
export function validateExpenseMetadata(name: string, description: string | null): ExpenseMetadataErrors {
    const errors: ExpenseMetadataErrors = {};
    if (!stripJavaWhitespace(name)) errors.name = 'required';
    else if (codePointCount(name) > EXPENSE_NAME_MAX_CODE_POINTS) errors.name = 'too_long';
    else if (hasControlCharacter(name, false)) errors.name = 'control_character';
    if (description !== null) {
        if (codePointCount(description) > EXPENSE_DESCRIPTION_MAX_CODE_POINTS) errors.description = 'too_long';
        else if (hasControlCharacter(description, true)) errors.description = 'control_character';
    }
    return errors;
}
