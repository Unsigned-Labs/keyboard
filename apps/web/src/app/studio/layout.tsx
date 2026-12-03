import type { ReactNode } from "react";
import { StudioProvider } from "./StudioContext";

export default function StudioLayout({ children }: { children: ReactNode }) {
  return <StudioProvider>{children}</StudioProvider>;
}
