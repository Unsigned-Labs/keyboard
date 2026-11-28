import type { Metadata } from "next";
import DownloadPage from "@/components/app/shared/DownloadPage";

export const metadata: Metadata = { title: "Download for Android · Keyboard by Unsigned" };

export default function AndroidDownload() {
  return (
    <DownloadPage title="Download for Android" description="Type in Assamese, Bangla, and Hindi from any Android app. Requires Android 7.0 or later.">
      <a href="/unsigned-keyboard.apk" download className="site-control site-primary mt-5">Download APK</a>
      <section className="mt-8 border-t pt-5">
        <h2 className="site-heading">Install and enable</h2>
        <ol className="mt-3 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>Open the downloaded APK. If Android asks, allow the browser or file manager to install this APK.</li>
          <li>Tap <strong>Install</strong>.</li>
          <li>Open your device settings, find <strong>On-screen keyboard</strong> or <strong>Manage keyboards</strong>, and enable Unsigned Keyboard.</li>
          <li>Open an app with a text field, tap the input method switcher, and select Unsigned Keyboard.</li>
        </ol>
      </section>
    </DownloadPage>
  );
}
