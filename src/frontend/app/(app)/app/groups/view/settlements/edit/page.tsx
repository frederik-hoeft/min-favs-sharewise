import type { Metadata } from 'next';
import { CorrectSettlement } from '../../_components/settlement-form/SettlementEditor';

export const metadata: Metadata = { title: 'Correct settlement' };
export default function Page() { return <CorrectSettlement />; }
