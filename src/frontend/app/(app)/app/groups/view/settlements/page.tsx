import type { Metadata } from 'next';
import { SettlementLedger } from '../_components/SettlementLedger';

export const metadata: Metadata = { title: 'Settlements' };
export default function Page() { return <SettlementLedger />; }
