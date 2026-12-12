import Link from "next/link";

const platforms = [
  {
    href: "/download/android",
    title: "Android",
    tag: "Zapstore & APK",
    description: "Full offline keyboard with English included out of the box, installable Indian language packs from the registry, swipe, autocorrect, emoji/kaomoji search, WordStyles, and optional offline voice & translation.",
  },
  {
    href: "/download/linux",
    title: "Linux",
    tag: "Universal installer",
    description: "Single-file installer that sets up IBus or Fcitx5 and loads signed offline voice & translation models.",
  },
  {
    href: "/download/browser",
    title: "Browser extension",
    tag: "Chrome & Firefox",
    description: "Type across web pages with phonetic, Romanized Latin, and English suggestions.",
  },
];

const explore = [
  { href: "/guide", title: "Typing Guide", description: "Phonetic, native-script, and Romanized Latin typing examples for Indian languages and English." },
  { href: "/browse", title: "Browse Packs", description: "Inspect layouts, dictionaries, transliteration schemes, and themes." },
  { href: "/studio", title: "Pack Studio", description: "Design custom layouts, themes, and rules and export standard pack ZIPs." },
  { href: "/docs", title: "Documentation", description: "Pack formats, signed registry verification, and build details." },
];

export default function Home() {
  return (
    <div className="site-width site-page">
      <h1 className="site-title">Type in Indian languages</h1>
      <p className="mt-4 max-w-xl leading-relaxed text-muted-foreground">
        Keyboard by Unsigned is an offline keyboard for Indian languages and English, powered by installable language packs — private on your device with no cloud typing or tracking.
      </p>
      <p className="native-text mt-4 flex flex-wrap gap-x-5 gap-y-1 text-xl" aria-label="Indian languages">
        <span lang="hi">हिन्दी</span>
        <span lang="bn">বাংলা</span>
        <span lang="as">অসমীয়া</span>
        <span lang="mr">मराठी</span>
        <span lang="ta">தமிழ்</span>
        <span lang="te">తెలుగు</span>
        <span lang="gu">ગુજરાતી</span>
        <span lang="kn">ಕನ್ನಡ</span>
        <span lang="ml">മലയാളം</span>
        <span lang="pa">ਪੰਜਾਬੀ</span>
        <span lang="or">ଓଡ଼ିଆ</span>
      </p>
      <div className="mt-6 flex flex-wrap gap-3">
        <Link href="/download" className="site-control site-primary">Download</Link>
        <Link href="/try" className="site-control">Try in browser</Link>
        <Link href="/guide" className="site-control">Typing Guide</Link>
      </div>

      <section className="mt-10 border-t pt-6">
        <h2 className="site-heading">Install on your device</h2>
        <div className="mt-4 grid gap-3 sm:grid-cols-3">
          {platforms.map(({ href, title, tag, description }) => (
            <Link key={href} href={href} className="group block rounded border p-4 transition-colors hover:border-foreground hover:bg-muted/40">
              <div className="flex items-baseline justify-between gap-2">
                <span className="font-semibold group-hover:underline">{title}</span>
                <span className="site-mono text-[11px] text-muted-foreground">{tag}</span>
              </div>
              <p className="mt-2 text-xs leading-relaxed text-muted-foreground">{description}</p>
            </Link>
          ))}
        </div>
      </section>

      <section className="mt-10 border-t pt-6">
        <h2 className="site-heading">Learn, browse, and customize</h2>
        <ul className="mt-4 divide-y border-y">
          {explore.map(({ href, title, description }) => (
            <li key={href} className="flex flex-wrap items-baseline gap-x-4 gap-y-0 pb-2.5 text-sm sm:pb-0">
              <Link href={href} className="site-link inline-flex min-h-11 shrink-0 items-center font-semibold sm:w-44">{title}</Link>
              <span className="block w-full text-muted-foreground sm:w-auto">{description}</span>
            </li>
          ))}
        </ul>
      </section>
    </div>
  );
}
