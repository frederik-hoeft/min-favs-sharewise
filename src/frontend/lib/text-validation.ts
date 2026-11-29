export function codePointCount(value: string): number {
    return Array.from(value).length;
}

/** Same as Java's `String.strip()`; `String.prototype.trim()` also removes no-break spaces. */
export function stripJavaWhitespace(value: string): string {
    const codePoints = Array.from(value);
    let start = 0;
    let end = codePoints.length;
    while (start < end && isJavaWhitespace(codePoints[start])) start += 1;
    while (end > start && isJavaWhitespace(codePoints[end - 1])) end -= 1;
    return codePoints.slice(start, end).join('');
}

const NON_BREAKING_SPACES = new Set([' ', ' ', ' ']);
const SEPARATOR = /^[\p{Zs}\p{Zl}\p{Zp}]$/u;

function isJavaWhitespace(codePoint: string): boolean {
    const value = codePoint.codePointAt(0) ?? 0;
    if ((value >= 0x09 && value <= 0x0D) || (value >= 0x1C && value <= 0x1F)) {
        return true;
    }
    return SEPARATOR.test(codePoint) && !NON_BREAKING_SPACES.has(codePoint);
}

/** ISO control characters; descriptions additionally allow `\n` and `\r\n` line breaks. */
export function hasControlCharacter(value: string, allowLineBreaks: boolean): boolean {
    for (let index = 0; index < value.length; index += 1) {
        const code = value.charCodeAt(index);
        const control = code <= 0x1F || (code >= 0x7F && code <= 0x9F) || code === 0x2028 || code === 0x2029;
        if (!control) continue;
        const lineBreak = code === 0x0A || (code === 0x0D && value.charCodeAt(index + 1) === 0x0A);
        if (!(allowLineBreaks && lineBreak)) return true;
    }
    return false;
}
