import { codePointCount, stripJavaWhitespace, hasControlCharacter } from '@/lib/text-validation';
export { codePointCount, stripJavaWhitespace } from '@/lib/text-validation';

/**
 * Basic client-side input hints; the full Unicode policy belongs to the backend. It gives immediate feedback only;
 * the backend validates and normalizes every request again and remains authoritative.
 */

export const GROUP_NAME_MAX_CODE_POINTS = 64;
export const GROUP_DESCRIPTION_MAX_CODE_POINTS = 512;

export type MetadataField = 'name' | 'description';
export type MetadataViolation = 'required' | 'too_long' | 'control_character' | 'unsupported_character';

export type MetadataErrors = Partial<Record<MetadataField, MetadataViolation>>;

export interface MetadataInput {
    readonly name: string;
    readonly description: string;
}

/** Validates both fields and reports every rejected one. */
export function validateGroupMetadata(input: MetadataInput): MetadataErrors {
    const errors: { -readonly [K in MetadataField]?: MetadataViolation } = {};
    const name = stripJavaWhitespace(input.name);
    if (name.length === 0) {
        errors.name = 'required';
    } else if (codePointCount(name) > GROUP_NAME_MAX_CODE_POINTS) {
        errors.name = 'too_long';
    } else if (hasControlCharacter(input.name, false)) {
        errors.name = 'control_character';
    }

    const description = stripJavaWhitespace(input.description);
    if (codePointCount(description) > GROUP_DESCRIPTION_MAX_CODE_POINTS) {
        errors.description = 'too_long';
    } else if (hasControlCharacter(input.description, true)) {
        errors.description = 'control_character';
    }
    return errors;
}

/** A blank description is absent, as on the server. */
export function normalizedDescription(description: string): string | null {
    const stripped = stripJavaWhitespace(description);
    return stripped.length === 0 ? null : stripped;
}
