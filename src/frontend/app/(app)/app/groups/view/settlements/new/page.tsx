import type { Metadata } from 'next';
import { CreateSettlement } from '../../_components/settlement-form/SettlementEditor';

export const metadata: Metadata = { title: 'Record settlement' };
export default function Page() { return <CreateSettlement />; }
