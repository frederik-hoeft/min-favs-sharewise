import type { Metadata } from 'next';
import { GroupBalances } from '../_components/GroupBalances';

export const metadata: Metadata = { title: 'Balances' };
export default function BalancesPage() { return <GroupBalances />; }
