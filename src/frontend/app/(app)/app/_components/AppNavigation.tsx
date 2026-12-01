"use client";

import { Avatar, Button, NavLink, Stack, Text } from "@mantine/core";
import { UsersThreeIcon } from "@phosphor-icons/react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { groupRoutes, groupEntryHref } from "./app-routes";
import { useGroupDirectory } from "./group-directory-context";
import styles from "./AppNavigation.module.scss";

/** Both responsive navigation surfaces consume the same authorized directory. */
export function AppNavigation({ onNavigate, rail = false, activeGroupId }: { onNavigate?: () => void; rail?: boolean; activeGroupId?: string }) {
  const pathname = usePathname();
  const { state, reload } = useGroupDirectory();
  const overview = pathname === groupRoutes.list || pathname === "/app";
  const classNames = rail ? { root: styles.railLink, section: styles.railSection, body: styles.railBody } : undefined;
  return <Stack gap="xs">
    <Text size="xs" fw={700} tt="uppercase" className={styles.label}>Groups</Text>
    <NavLink component={Link} href={groupRoutes.list} label="All groups" aria-label="All groups" leftSection={<UsersThreeIcon size="1.25rem" aria-hidden="true" />} active={overview} aria-current={overview ? "page" : undefined} onClick={onNavigate} classNames={classNames} />
    {state.status === "ready" && state.data.items.map(group => {
      const active = activeGroupId === group.id;
      return <NavLink key={group.id} component={Link} href={groupEntryHref(group.id)} label={<Text size="sm" fw={active ? 650 : undefined} truncate>{group.name}</Text>} title={group.name} aria-label={group.name}
        leftSection={<Avatar name={group.name} size="sm" radius="md" aria-hidden="true" />} active={active} aria-current={active ? "location" : undefined} onClick={onNavigate} classNames={classNames} />;
    })}
    {state.status === "loading" && <Text size="xs" c="dimmed" className={rail ? styles.railMessage : undefined}>Loading groups…</Text>}
    {state.status === "failed" && <Button variant="subtle" size="xs" className={rail ? styles.railMessage : undefined} onClick={() => void reload()}>Retry group navigation</Button>}
  </Stack>;
}
