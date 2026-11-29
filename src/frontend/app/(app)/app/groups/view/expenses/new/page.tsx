import type { Metadata } from 'next';
import { CreateExpense } from '../../_components/expense-form/CreateExpense';

export const metadata: Metadata = { title: 'New expense' };
export default function NewExpensePage() { return <CreateExpense />; }
