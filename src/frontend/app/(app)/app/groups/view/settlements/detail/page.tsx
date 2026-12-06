import type { Metadata } from 'next';
import { SettlementDetails } from '../../_components/SettlementDetails';

export const metadata: Metadata = { title: 'Settlement details' };
export default function Page() { return <SettlementDetails />; }
