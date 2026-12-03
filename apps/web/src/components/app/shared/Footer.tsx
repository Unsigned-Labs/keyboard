import Link from "next/link";

export default function Footer() {
  return (
    <footer className="border-t">
      <div className="site-width flex min-h-16 flex-wrap items-center justify-between gap-x-6 gap-y-2 py-4 text-sm text-muted-foreground">
        <span>
          Keyboard by <a className="site-link" href="https://unsigned.in">Unsigned</a> · Offline by default
        </span>
        <nav aria-label="Footer navigation" className="flex flex-wrap gap-x-4 gap-y-1">
          <Link className="site-link" href="/download">Download</Link>
          <Link className="site-link" href="/try">Try</Link>
          <Link className="site-link" href="/guide">Guide</Link>
          <Link className="site-link" href="/browse">Packs</Link>
          <Link className="site-link" href="/studio">Studio</Link>
          <Link className="site-link" href="/docs">Docs</Link>
          <a className="site-link" href="https://github.com/Unsigned-Labs/keyboard/releases">Releases</a>
          <a className="site-link" href="https://github.com/Unsigned-Labs/keyboard">GitHub</a>
        </nav>
      </div>
    </footer>
  );
}
