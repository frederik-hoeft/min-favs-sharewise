'use client';
import { Text } from '@mantine/core';

const timestampFormat = new Intl.DateTimeFormat('en-US', { year: 'numeric', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit', timeZoneName: 'short' });

export function FinancialTimestamp({ value }: { value: string }) {
    return <Text component="time" dateTime={value} size="xs" c="dimmed">{timestampFormat.format(new Date(value))}</Text>;
}
