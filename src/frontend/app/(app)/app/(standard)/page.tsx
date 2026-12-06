import type { Metadata } from "next";
import { AppIndexRedirect } from "../_components/AppIndexRedirect";

export const metadata: Metadata = { title: "Groups" };

export default function WorkspacePage() {
  return <AppIndexRedirect />;
}
