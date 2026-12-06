import type { Metadata } from "next";
import DownloadPage from "@/components/app/shared/DownloadPage";
import ReleaseLink from "@/components/app/shared/ReleaseLink";

export const metadata: Metadata = { title: "Download for Linux · Keyboard by Unsigned" };

export default function LinuxDownload() {
  return (
    <DownloadPage
      title="Download for Linux"
      description="Type across Linux apps with IBus, and manage Nostr-verified offline voice & translation models."
    >
      <div className="mt-5 flex flex-wrap gap-3">
        <ReleaseLink
          track="linux"
          assetName="unsigned-keyboard-linux-x86_64.run"
          showVersion
          className="site-control site-primary"
        >
          Download Universal Installer (.run)
        </ReleaseLink>
        <ReleaseLink track="linux" className="site-control">
          All releases &amp; checksums
        </ReleaseLink>
      </div>
      <p className="mt-3 text-xs text-muted-foreground">
        One executable for Ubuntu, Debian, Fedora, Arch, openSUSE, and other x86_64 Linux distros. Installs per-user (no <code className="site-mono">sudo</code> needed) and configures IBus or Fcitx5 automatically.
      </p>

      <section className="mt-8 border-t pt-5">
        <h2 className="site-heading">Quick install</h2>
        <ol className="mt-3 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>
            Mark the downloaded file as executable: right-click → <strong>Properties</strong> → <strong>Allow executing as program</strong>, or run{" "}
            <code className="site-mono break-words">chmod +x unsigned-keyboard-linux-x86_64.run</code>.
          </li>
          <li>
            Run <code className="site-mono break-words">./unsigned-keyboard-linux-x86_64.run</code>. It installs <code className="site-mono">unsigned-keyboard</code>, bundles the language packs, detects IBus or Fcitx5, and tells you clearly if any system package (such as <code className="site-mono">python3-gi</code>) needs to be installed.
          </li>
          <li>
            In your desktop keyboard settings (or <code className="site-mono">ibus-setup</code> / <code className="site-mono">fcitx5-configtool</code>), add Assamese, Bangla, or Hindi (Unsigned).
          </li>
          <li>
            Optional: run <code className="site-mono break-words">unsigned-keyboard registry list</code> to download signed offline speech-to-text and translation models.
          </li>
        </ol>
      </section>

      <details className="mt-8 rounded border p-4">
        <summary className="cursor-pointer text-sm font-semibold">
          Looking for distro-specific options? (.deb, .rpm, .tar.gz)
        </summary>
        <div className="mt-4 space-y-3 border-t pt-4 text-sm">
          <p className="text-muted-foreground">
            Distro packages declare OS dependencies via <code className="site-mono">apt</code> / <code className="site-mono">dnf</code> and are tracked by your system package manager. All packages and SHA-256 checksums are attached to each GitHub Release.
          </p>
          <ul className="space-y-2">
            <li>
              <strong>Debian, Ubuntu, Mint, Pop!_OS (.deb):</strong>{" "}
              <ReleaseLink track="linux" assetPattern="\.deb$" className="site-link">Download .deb from Releases</ReleaseLink>, then run{" "}
              <code className="site-mono break-words">sudo apt install ./unsigned-keyboard_*.deb</code>.
            </li>
            <li>
              <strong>Fedora, RHEL, openSUSE (.rpm):</strong>{" "}
              <ReleaseLink track="linux" assetPattern="\.rpm$" className="site-link">Download .rpm from Releases</ReleaseLink>, then run{" "}
              <code className="site-mono break-words">sudo dnf install ./unsigned-keyboard-*.rpm</code>.
            </li>
            <li>
              <strong>Arch, NixOS, or manual archive (.tar.gz):</strong>{" "}
              <ReleaseLink track="linux" assetPattern="^unsigned-keyboard-linux-.*\.tar\.gz$" className="site-link">Download .tar.gz from Releases</ReleaseLink>, extract, and run{" "}
              <code className="site-mono">sudo ./install.sh</code>.
            </li>
          </ul>
        </div>
      </details>
    </DownloadPage>
  );
}
