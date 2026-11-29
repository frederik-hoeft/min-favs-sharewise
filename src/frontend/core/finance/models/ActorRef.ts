import type { ActorStatus } from './ActorStatus.ts';

export interface ActorRef {
    readonly userId: string;
    readonly status: ActorStatus;
}
