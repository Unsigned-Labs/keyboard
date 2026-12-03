import Link from "next/link";

const actions = [
  { href: "/try", title: "Try in browser", description: "Type with phonetic, Romanized Latin, or English input without installing anything." },
  { href: "/download/android", title: "Download for Android", description: "Use the keyboard in any Android app." },
  { href: "/download/linux", title: "Download for Linux", description: "Add a system-wide input method through IBus." },
  { href: "/download/browser", title: "Browser extension", description: "Install the extension for Chromium or Firefox." },
  { href: "/studio", title: "Pack Studio", description: "Design layouts, themes, and transliteration rules, and export standard packs." },
  { href: "/browse", title: "Browse packs", description: "Inspect and download bundled language, layout, dictionary, and theme packs." },
];

export default function Home() {
  return (
    <div className="site-width site-page">
      <h1 className="site-title">Type in Indian languages</h1>
      <p className="mt-4 max-w-xl leading-relaxed text-muted-foreground">
        Keyboard by Unsigned turns what you type in Latin letters into Assamese, Bangla, or Hindi.
        Use it in your browser or install it to type in other apps.
      </p>
      <p className="native-text mt-4 flex flex-wrap gap-x-5 gap-y-1 text-xl" aria-label="Assamese, Bangla, Hindi">
        <span lang="as">অসমীয়া</span><span lang="bn">বাংলা</span><span lang="hi">हिन्दी</span>
      </p>
      <ul className="mt-7 divide-y border-y">
        {actions.map(({ href, title, description }) => (
          <li key={href} className="flex flex-wrap items-baseline gap-x-4 gap-y-0 pb-2.5 text-sm sm:pb-0">
            <Link href={href} className="site-link inline-flex min-h-11 shrink-0 items-center font-semibold sm:w-44">{title}</Link>
            <span className="block w-full text-muted-foreground sm:w-auto">{description}</span>
          </li>
        ))}
      </ul>
    </div>
  );
}
