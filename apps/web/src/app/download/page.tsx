import type { Metadata } from "next";
import Link from "next/link";
import DownloadPage from "@/components/app/shared/DownloadPage";

export const metadata: Metadata = { title: "Download · Keyboard by Unsigned" };

const options = [
  {
    href: "/download/android",
    title: "Android",
    badge: "Zapstore · APK",
    summary: "Android 7.0+ offline keyboard with English included out of the box and installable Indian language packs from the registry. Signed via GitHub Releases and Zapstore.",
    cta: "Get for Android",
  },
  {
    href: "/download/linux",
    title: "Linux",
    badge: "Universal .run · .deb · .rpm",
    summary: "Single-file universal installer for IBus and Fcitx5, plus offline voice and translation model management.",
    cta: "Get for Linux",
  },
  {
    href: "/download/browser",
    title: "Browser extension",
    badge: "Chrome · Firefox",
    summary: "Type across web pages with phonetic, Romanized Latin, and English predictions.",
    cta: "Get extension",
  },
];

export default function DownloadHub() {
  return (
    <DownloadPage
      title="Download"
      description="Choose your platform. All releases and SHA-256 checksums are published on GitHub Releases."
    >
      <div className="mt-6 grid gap-4">
        {options.map(({ href, title, badge, summary, cta }) => (
          <div key={href} className="rounded border p-5">
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <h2 className="site-heading">{title}</h2>
              <span className="site-mono text-xs text-muted-foreground">{badge}</span>
            </div>
            <p className="mt-2 text-sm text-muted-foreground">{summary}</p>
            <div className="mt-4">
              <Link href={href} className="site-control site-primary">{cta}</Link>
            </div>
          </div>
        ))}
      </div>
      <p className="mt-6 text-sm text-muted-foreground">
        Want to test without installing? <Link href="/try" className="site-link">Try in your browser</Link> or read the <Link href="/guide" className="site-link">Typing Guide</Link>.
      </p>
    </DownloadPage>
  );
}
