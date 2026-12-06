import type { Metadata } from 'next';
import { ExpenseDetails } from '../../_components/ExpenseDetails';

export const metadata: Metadata = { title: 'Expense details' };
export default function ExpenseDetailPage() { return <ExpenseDetails />; }
