import type { Metadata } from 'next';
import { ExpenseLedger } from './_components/ExpenseLedger';

export const metadata: Metadata = { title: 'Group' };
export default function GroupViewPage() { return <ExpenseLedger />; }
