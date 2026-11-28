import type { Metadata } from "next";
import DownloadPage from "@/components/app/shared/DownloadPage";

export const metadata: Metadata = { title: "Download for Linux · Keyboard by Unsigned" };

export default function LinuxDownload() {
  return (
    <DownloadPage title="Download for Linux" description="Type across Linux applications using the IBus input method. The archive includes an installation script and a README.">
      <a href="/unsigned-keyboard-linux-1.0.0.tar.gz" download className="site-control site-primary mt-5">Download .tar.gz</a>
      <section className="mt-8 border-t pt-5">
        <h2 className="site-heading">Install with IBus</h2>
        <ol className="mt-3 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>Install IBus and Python GObject bindings. On Ubuntu and Debian, run <code className="site-mono break-words">sudo apt install ibus python3-gi</code>; on Fedora, run <code className="site-mono break-words">sudo dnf install ibus python3-gobject</code>.</li>
          <li>Extract the archive and open the <code className="site-mono break-words">unsigned-keyboard-linux</code> folder.</li>
          <li>Read the bundled README, then run <code className="site-mono">sudo ./install.sh</code>.</li>
          <li>In your keyboard settings, add Assamese (Unsigned), Bangla (Unsigned), or Hindi (Unsigned) as an input source.</li>
        </ol>
      </section>
    </DownloadPage>
  );
}
