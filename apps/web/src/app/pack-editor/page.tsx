import type { Metadata } from "next";
import PackEditor from "./PackEditor";

export const metadata: Metadata = {
  title: "Pack editor · Keyboard by Unsigned",
  description: "Edit and test a keyboard pack locally in your browser.",
};

export default function PackEditorPage() {
  return <PackEditor />;
}
