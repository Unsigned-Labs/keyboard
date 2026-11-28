import Link from "next/link";

export default function DownloadPage({ title, description, children }: {
  title: string;
  description: string;
  children: React.ReactNode;
}) {
  return (
    <div className="site-width site-page">
      <Link href="/" className="site-link mb-3 inline-flex min-h-11 items-center text-sm text-muted-foreground">← Overview</Link>
      <h1 className="site-title">{title}</h1>
      <p className="mt-3 max-w-xl text-muted-foreground">{description}</p>
      {children}
    </div>
  );
}
