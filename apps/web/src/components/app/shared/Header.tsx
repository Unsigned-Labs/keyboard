import Image from "next/image";
import Link from "next/link";

export default function Header() {
  return (
    <header className="border-b">
      <div className="site-width site-header">
        <Link href="/" className="site-brand" aria-label="Keyboard by Unsigned home">
          <Image src="/keyboard-icon.svg" alt="" width={22} height={22} />
          <span>Keyboard by Unsigned</span>
        </Link>
        <nav aria-label="Main navigation" className="site-nav">
          <Link href="/try">Try</Link>
          <Link href="/guide">Typing Guide</Link>
          <Link href="/studio">Pack Studio</Link>
          <Link href="/browse">Browse Packs</Link>
        </nav>
      </div>
    </header>
  );
}
