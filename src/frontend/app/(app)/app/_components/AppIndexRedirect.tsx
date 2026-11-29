"use client";

import { Text } from "@mantine/core";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { groupRoutes } from "./app-routes";

/** Client-side replacement also works with the static-export deployment. */
export function AppIndexRedirect() {
  const router = useRouter();
  useEffect(() => { router.replace(groupRoutes.list); }, [router]);
  return <Text role="status">Opening your groups… <Link href={groupRoutes.list}>Open groups</Link></Text>;
}
