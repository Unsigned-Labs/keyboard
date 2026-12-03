"use client";

import Image from "next/image";
import Link from "next/link";
import { usePathname } from "next/navigation";

const NAV_ITEMS = [
  { href: "/download", label: "Download", match: (p: string) => p === "/download" || p.startsWith("/download/") },
  { href: "/try", label: "Try", match: (p: string) => p === "/try" },
  { href: "/guide", label: "Typing Guide", match: (p: string) => p === "/guide" },
  { href: "/browse", label: "Browse Packs", match: (p: string) => p === "/browse" },
  { href: "/studio", label: "Pack Studio", match: (p: string) => p === "/studio" || p.startsWith("/studio/") },
];

export default function Header() {
  const pathname = usePathname() || "/";

  return (
    <header className="sticky top-0 z-30 border-b bg-background/95 backdrop-blur">
      <div className="site-width site-header">
        <Link href="/" className="site-brand" aria-label="Keyboard by Unsigned home">
          <Image src="/keyboard-icon.svg" alt="" width={22} height={22} />
          <span>Keyboard by Unsigned</span>
        </Link>
        <nav aria-label="Main navigation" className="site-nav">
          {NAV_ITEMS.map(({ href, label, match }) => {
            const active = match(pathname);
            return (
              <Link
                key={href}
                href={href}
                aria-current={active ? "page" : undefined}
                className={active ? "font-semibold text-foreground underline underline-offset-4" : undefined}
              >
                {label}
              </Link>
            );
          })}
        </nav>
      </div>
    </header>
  );
}
