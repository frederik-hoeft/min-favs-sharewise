import type { Metadata } from 'next';
import { FinancialHistory } from '../_components/FinancialHistory';

export const metadata: Metadata = { title: 'History' };
export default function HistoryPage() { return <FinancialHistory />; }
