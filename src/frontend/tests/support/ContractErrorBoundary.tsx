import { Component, type ReactNode } from 'react';

/** Test-only observer for errors that must escape ordinary feature recovery. */
export class ContractErrorBoundary extends Component<{ children: ReactNode }, { error?: Error }> {
    state: { error?: Error } = {};

    static getDerivedStateFromError(error: Error) { return { error }; }

    render() {
        return this.state.error ? <div role="alert">{this.state.error.message}</div> : this.props.children;
    }
}
