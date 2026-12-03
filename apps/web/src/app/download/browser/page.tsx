import type { Metadata } from "next";
import DownloadPage from "@/components/app/shared/DownloadPage";

export const metadata: Metadata = { title: "Browser extension · Keyboard by Unsigned" };

const RELEASES_BASE = "https://github.com/Unsigned-Labs/keyboard/releases/latest";

export default function BrowserDownload() {
  return (
    <DownloadPage title="Browser extension" description="Type in Assamese, Bangla, Hindi, and English on web pages. Download the ZIP for your browser from GitHub Releases, then load it unpacked.">
      <section className="mt-7 border-t pt-5">
        <h2 className="site-heading">Chrome and Chromium</h2>
        <div className="mt-3 flex flex-wrap gap-3">
          <a href={`${RELEASES_BASE}/download/extension-chrome.zip`} className="site-control site-primary">Download Chrome ZIP</a>
          <a href={RELEASES_BASE} target="_blank" rel="noreferrer" className="site-control">Releases &amp; checksums</a>
        </div>
        <ol className="mt-4 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>Unzip the download.</li>
          <li>In Chrome, open <code className="site-mono">chrome://extensions</code> and turn on <strong>Developer mode</strong>.</li>
          <li>Choose <strong>Load unpacked</strong> and select the unzipped folder.</li>
        </ol>
      </section>
      <section className="mt-7 border-t pt-5">
        <h2 className="site-heading">Firefox</h2>
        <a href={`${RELEASES_BASE}/download/extension-firefox.zip`} className="site-control mt-3">Download Firefox ZIP</a>
        <ol className="mt-4 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>Unzip the download.</li>
          <li>Open <code className="site-mono">about:debugging</code> and select <strong>This Firefox</strong>.</li>
          <li>Choose <strong>Load Temporary Add-on</strong> and select <code className="site-mono">manifest.json</code> in the unzipped folder. Repeat after restarting Firefox.</li>
        </ol>
      </section>
    </DownloadPage>
  );
}
