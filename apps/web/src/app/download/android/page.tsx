import type { Metadata } from "next";
import DownloadPage from "@/components/app/shared/DownloadPage";
import ReleaseLink from "@/components/app/shared/ReleaseLink";

export const metadata: Metadata = { title: "Download for Android · Keyboard by Unsigned" };

export default function AndroidDownload() {
  return (
    <DownloadPage title="Download for Android" description="Type in Indian languages and English from any Android app. English is included out of the box; install Indian language packs from the pack registry during onboarding or in Settings. Offline by default; requires Android 7.0 or later.">
      <div className="mt-5 flex flex-wrap gap-3">
        <ReleaseLink
          track="android"
          assetPattern="^keyboard-.*-release\.apk$"
          showVersion
          className="site-control site-primary"
        >
          Download APK
        </ReleaseLink>
        <ReleaseLink track="android" className="site-control">
          GitHub Release &amp; checksum
        </ReleaseLink>
        <a href="https://zapstore.dev" target="_blank" rel="noreferrer" className="site-control">
          Install via Zapstore
        </a>
      </div>
      <p className="mt-3 text-xs text-muted-foreground">
        App ID: <code className="site-mono">in.unsigned.keyboard</code> · Signed release APK and <code className="site-mono">.sha256</code> checksum are attached to each GitHub Release and published automatically to Zapstore.
      </p>
      <section className="mt-8 border-t pt-5">
        <h2 className="site-heading">Install and enable</h2>
        <ol className="mt-3 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>Install from <strong>Zapstore</strong> (search for <em>Keyboard by Unsigned</em>) or download <code className="site-mono">keyboard-*-release.apk</code> from GitHub Releases.</li>
          <li>Open the APK if installing manually, allow installs from your browser or file manager if prompted, and tap <strong>Install</strong>.</li>
          <li>Open <strong>Keyboard by Unsigned</strong> to complete onboarding: enable the keyboard in Android settings, select it as your input method, and install your Indian language packs from the pack registry (English is included out of the box; manage packs anytime in <strong>Settings</strong>).</li>
          <li>Open any app with a text field and tap the globe key to switch between your enabled typing styles.</li>
        </ol>
      </section>
    </DownloadPage>
  );
}
