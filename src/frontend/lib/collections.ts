/** Assert a consumer's identity precondition before constructing keyed state or rendering keyed siblings. */
export function assertUniqueBy<T>(items: readonly T[], key: (item: T) => string, context: string): void {
    const seen = new Set<string>();
    for (const item of items) {
        const id = key(item);
        if (seen.has(id)) throw new Error(`${context}: expected unique identities`);
        seen.add(id);
    }
}
