import type { Metadata } from "next";
import DownloadPage from "@/components/app/shared/DownloadPage";
import ReleaseLink from "@/components/app/shared/ReleaseLink";

export const metadata: Metadata = { title: "Download for Linux · Keyboard by Unsigned" };

export default function LinuxDownload() {
  return (
    <DownloadPage
      title="Download for Linux"
      description="Type in Indian languages and English across Linux apps with Fcitx5 or IBus, and install Nostr-verified language packs and offline voice & translation models from the registry."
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
        One executable for Ubuntu, Debian, Fedora, Arch, openSUSE, and other x86_64 Linux distros. Run with <code className="site-mono">sudo</code> to install system-wide and configure Fcitx5 or IBus automatically.
      </p>

      <section className="mt-8 border-t pt-5">
        <h2 className="site-heading">Quick install</h2>
        <ol className="mt-3 list-decimal space-y-2 pl-5 text-sm leading-relaxed">
          <li>
            Mark the downloaded file as executable:{" "}
            <code className="site-mono break-words">chmod +x unsigned-keyboard-linux-x86_64.run</code>.
          </li>
          <li>
            Run <code className="site-mono break-words">sudo ./unsigned-keyboard-linux-x86_64.run</code>. It installs <code className="site-mono">unsigned-keyboard</code> and <code className="site-mono">unsigned-keyboard-gui</code> system-wide, bundles the language packs, configures Fcitx5 or IBus, and tells you clearly if any system package (such as <code className="site-mono">python3-gi</code> for IBus) needs to be installed.
          </li>
          <li>
            Restart your input method daemon as your normal user: <code className="site-mono">fcitx5 -dr</code> (for Fcitx5) or <code className="site-mono">ibus restart</code> (for IBus), or log out and back in.
          </li>
          <li>
            In your desktop keyboard settings (or <code className="site-mono">fcitx5-configtool</code> / <code className="site-mono">ibus-setup</code>), add your installed Keyboard by Unsigned input sources, or launch <strong>Keyboard by Unsigned</strong> (<code className="site-mono">unsigned-keyboard-gui</code>) to manage language packs and settings.
          </li>
          <li>
            Run <code className="site-mono break-words">unsigned-keyboard registry list</code> to browse and install signed Indian language packs, offline speech-to-text models, and translation models.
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
