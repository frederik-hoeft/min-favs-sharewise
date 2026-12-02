import { act, renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { FinancialInteractionProvider, useFinancialInteraction } from '@/app/(app)/app/groups/view/_components/financial-interaction';

describe('Financial interaction reservation', () => {
    it('admits only one owner synchronously and ignores another owner’s release', () => {
        const { result } = renderHook(() => ({ first: useFinancialInteraction(), second: useFinancialInteraction() }), { wrapper: FinancialInteractionProvider });
        act(() => {
            const { first, second } = result.current;
            expect(first.acquire()).toBe(true);
            expect(first.isHeld()).toBe(true);
            expect(second.acquire()).toBe(false);
            second.release();
            expect(first.isHeld()).toBe(true);
        });
        expect(result.current.second.blocked).toBe(true);
        act(() => {
            const { first, second } = result.current;
            first.release();
            expect(second.acquire()).toBe(true);
            first.release();
            expect(second.isHeld()).toBe(true);
        });
        expect(result.current.first.blocked).toBe(true);
    });
});
