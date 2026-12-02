"use client";

import { ActionIcon, Anchor, Group, Stack, Text, Title } from "@mantine/core";
import { UsersThreeIcon, PencilSimpleIcon } from "@phosphor-icons/react";
import { useEffect, useId, useRef, useState } from "react";
import { useShellAsideControls } from "../../_components/shell-aside-context";
import styles from "./GroupWorkspaceHeader.module.scss";

const DESCRIPTION_LINES = 3;

/** Group context is available independently of the active financial resource. */
export function GroupWorkspaceHeader({ name, description, onEdit, busy = false }: { name: string; description: string | null; onEdit?: () => void; busy?: boolean }) {
  const { registerTrigger, expanded, panelId, modal, toggle } = useShellAsideControls();
  return <Stack gap="xs">
    <Group justify="space-between" align="flex-start" wrap="nowrap">
      <Title order={1} className={styles.name}>{name}</Title>
      <Group gap={4} wrap="nowrap" flex="0 0 auto">
        {onEdit && <ActionIcon variant="subtle" size="lg" aria-label="Edit details" title="Edit details" disabled={busy} onClick={onEdit}><PencilSimpleIcon size="1.25rem" aria-hidden /></ActionIcon>}
      <ActionIcon ref={registerTrigger} variant="subtle" size="lg" flex="0 0 auto"
        aria-label="Group information" title="Group information" aria-expanded={expanded}
        aria-controls={expanded ? panelId : undefined} aria-haspopup={modal ? "dialog" : undefined}
        onClick={toggle}><UsersThreeIcon size="1.25rem" aria-hidden="true" /></ActionIcon>
      </Group>
    </Group>
    {description && <GroupDescription key={description} text={description} />}
  </Stack>;
}

function GroupDescription({ text }: { text: string }) {
  const ref = useRef<HTMLParagraphElement>(null);
  const toggleRef = useRef<HTMLButtonElement>(null);
  const id = useId();
  const [expanded, setExpanded] = useState(false);
  const [truncated, setTruncated] = useState(false);

  useEffect(() => {
    const element = ref.current;
    if (!element) return;
    const measure = () => {
      // When expanded, measure against the collapsed line budget rather than the visible height.
      // scrollHeight also includes content clipped by CSS line-clamp.
      const lineHeight = Number.parseFloat(getComputedStyle(element).lineHeight);
      const collapsedHeight = expanded && Number.isFinite(lineHeight) ? DESCRIPTION_LINES * lineHeight : element.clientHeight;
      const overflow = element.scrollHeight - collapsedHeight > 1;
      // Preserve focus before removing a focused expansion control.
      if (!overflow && toggleRef.current && document.activeElement === toggleRef.current) {
        element.focus({ preventScroll: true });
      }
      setTruncated(overflow);
      if (!overflow && expanded) setExpanded(false);
    };
    measure();
    const observer = typeof ResizeObserver === "undefined" ? undefined : new ResizeObserver(measure);
    observer?.observe(element);
    document.fonts?.addEventListener("loadingdone", measure);
    return () => { observer?.disconnect(); document.fonts?.removeEventListener("loadingdone", measure); };
  }, [expanded, text]);

  return <Stack gap={4} align="flex-start">
    <Text ref={ref} tabIndex={-1} id={id} size="sm" c="dimmed" lineClamp={expanded ? undefined : DESCRIPTION_LINES} className={styles.description}>{text}</Text>
    {truncated && <Anchor ref={toggleRef} component="button" type="button" size="xs" fw={600} aria-expanded={expanded} aria-controls={id}
      onClick={() => setExpanded(value => !value)}>{expanded ? "Show less" : "Show more"}</Anchor>}
  </Stack>;
}
