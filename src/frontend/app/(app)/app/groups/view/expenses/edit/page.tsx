import type { Metadata } from 'next';
import { CorrectExpense } from '../../_components/expense-form/CorrectExpense';

export const metadata: Metadata = { title: 'Correct expense' };
export default function EditExpensePage() { return <CorrectExpense />; }
