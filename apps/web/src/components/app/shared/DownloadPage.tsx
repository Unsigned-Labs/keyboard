"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";

const PLATFORMS = [
  { href: "/download", label: "All platforms" },
  { href: "/download/android", label: "Android" },
  { href: "/download/linux", label: "Linux" },
  { href: "/download/browser", label: "Browser" },
];

export default function DownloadPage({ title, description, children }: {
  title: string;
  description: string;
  children: React.ReactNode;
}) {
  const pathname = usePathname() || "/download";
  return (
    <div className="site-width site-page">
      <nav aria-label="Breadcrumb" className="mb-3 flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
        <Link href="/" className="site-link">Home</Link>
        <span aria-hidden="true">/</span>
        {pathname === "/download" ? (
          <span className="font-medium text-foreground">Download</span>
        ) : (
          <>
            <Link href="/download" className="site-link">Download</Link>
            <span aria-hidden="true">/</span>
            <span className="font-medium text-foreground">{title}</span>
          </>
        )}
      </nav>
      <div role="navigation" aria-label="Download platforms" className="mb-6 flex flex-wrap gap-2">
        {PLATFORMS.map(({ href, label }) => {
          const active = pathname === href;
          return (
            <Link
              key={href}
              href={href}
              aria-current={active ? "page" : undefined}
              className={`site-control ${active ? "site-primary" : ""}`}
            >
              {label}
            </Link>
          );
        })}
      </div>
      <h1 className="site-title">{title}</h1>
      <p className="mt-3 max-w-xl text-muted-foreground">{description}</p>
      {children}
    </div>
  );
}
