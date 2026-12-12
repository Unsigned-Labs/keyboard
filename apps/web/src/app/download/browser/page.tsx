import type { Metadata } from "next";
import DownloadPage from "@/components/app/shared/DownloadPage";
import ReleaseLink from "@/components/app/shared/ReleaseLink";

export const metadata: Metadata = { title: "Browser extension · Keyboard by Unsigned" };

export default function BrowserDownload() {
  return (
    <DownloadPage title="Browser extension" description="Type in Indian languages and English on web pages. Download the ZIP for your browser from GitHub Releases, then load it unpacked.">
      <section className="mt-7 border-t pt-5">
        <h2 className="site-heading">Chrome and Chromium</h2>
        <div className="mt-3 flex flex-wrap gap-3">
          <ReleaseLink track="extension" assetName="extension-chrome.zip" showVersion className="site-control site-primary">Download Chrome ZIP</ReleaseLink>
          <ReleaseLink track="extension" className="site-control">Releases &amp; checksums</ReleaseLink>
        </div>
        <ol className="mt-4 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>Unzip the download.</li>
          <li>In Chrome, open <code className="site-mono">chrome://extensions</code> and turn on <strong>Developer mode</strong>.</li>
          <li>Choose <strong>Load unpacked</strong> and select the unzipped folder.</li>
        </ol>
      </section>
      <section className="mt-7 border-t pt-5">
        <h2 className="site-heading">Firefox</h2>
        <ReleaseLink track="extension" assetName="extension-firefox.zip" showVersion className="site-control mt-3">Download Firefox ZIP</ReleaseLink>
        <ol className="mt-4 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>Unzip the download.</li>
          <li>Open <code className="site-mono">about:debugging</code> and select <strong>This Firefox</strong>.</li>
          <li>Choose <strong>Load Temporary Add-on</strong> and select <code className="site-mono">manifest.json</code> in the unzipped folder. Repeat after restarting Firefox.</li>
        </ol>
      </section>
    </DownloadPage>
  );
}
