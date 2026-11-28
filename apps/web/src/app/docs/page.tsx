import Link from "next/link";

export default function Docs() {
  return (
    <div className="site-width site-page">
      <h1 className="site-title">Documentation</h1>
      <p className="mt-3 text-muted-foreground">Find typing help, edit a language pack, or read the project source.</p>
      <ul className="mt-6 divide-y border-y">
        <li><Link className="site-link inline-flex min-h-11 items-center" href="/typing-info">Typing Guide</Link></li>
        <li><Link className="site-link inline-flex min-h-11 items-center" href="/pack-editor">Pack Editor</Link></li>
        <li><a className="site-link inline-flex min-h-11 items-center" href="https://github.com/Unsigned-Labs/keyboard">Source and README on GitHub</a></li>
      </ul>
    </div>
  );
}
