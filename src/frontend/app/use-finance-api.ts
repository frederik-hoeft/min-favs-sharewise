import { useMemo } from 'react';
import { useAuthenticatedApis } from '@/app/identity-provider';
import { FinanceApi } from '@/core/finance/finance-api';

/** Uses the authenticated lifetime of the enclosing workspace. */
export function useFinanceApi(): FinanceApi {
    const { api } = useAuthenticatedApis();
    return useMemo(() => new FinanceApi(api), [api]);
}
