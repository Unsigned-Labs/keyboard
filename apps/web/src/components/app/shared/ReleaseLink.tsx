"use client";

import { useEffect, useState } from "react";

export type ReleaseTrack = "android" | "linux" | "extension";

const REPO = "Unsigned-Labs/keyboard";
export const RELEASES_INDEX_URL = `https://github.com/${REPO}/releases`;
const RELEASES_API_URL = `https://api.github.com/repos/${REPO}/releases?per_page=25`;

interface GitHubAsset {
  name: string;
  browser_download_url: string;
}

interface GitHubRelease {
  tag_name: string;
  html_url: string;
  draft: boolean;
  prerelease: boolean;
  assets?: GitHubAsset[];
}

let releasesPromise: Promise<GitHubRelease[]> | null = null;

function fetchReleases(): Promise<GitHubRelease[]> {
  if (!releasesPromise) {
    releasesPromise = fetch(RELEASES_API_URL, {
      headers: { Accept: "application/vnd.github+json" },
    })
      .then((res) => (res.ok ? res.json() : []))
      .then((data) => (Array.isArray(data) ? (data as GitHubRelease[]) : []))
      .catch(() => []);
  }
  return releasesPromise;
}

function findLatestForTrack(releases: GitHubRelease[], track: ReleaseTrack): GitHubRelease | null {
  const published = releases.filter((r) => !r.draft && !r.prerelease);
  const prefix = `${track}-v`;
  return (
    published.find((r) => r.tag_name.startsWith(prefix)) ??
    published.find((r) => /^v[0-9]+\.[0-9]+\.[0-9]+$/.test(r.tag_name)) ??
    null
  );
}

export function useLatestRelease(track: ReleaseTrack): GitHubRelease | null {
  const [release, setRelease] = useState<GitHubRelease | null>(null);
  useEffect(() => {
    let active = true;
    fetchReleases().then((list) => {
      if (active) setRelease(findLatestForTrack(list, track));
    });
    return () => {
      active = false;
    };
  }, [track]);
  return release;
}

interface ReleaseLinkProps {
  track: ReleaseTrack;
  /** Exact asset filename or prefix/suffix matcher to link directly to an attached asset. */
  assetName?: string;
  /** Optional regex string (e.g. "^keyboard-.*-release\\.apk$") when asset name includes the version. */
  assetPattern?: string;
  className?: string;
  children: React.ReactNode;
  showVersion?: boolean;
}

export default function ReleaseLink({
  track,
  assetName,
  assetPattern,
  className,
  children,
  showVersion = false,
}: ReleaseLinkProps) {
  const release = useLatestRelease(track);

  let href = RELEASES_INDEX_URL;
  let isDirectAsset = false;

  if (release) {
    href = release.html_url || RELEASES_INDEX_URL;
    const assets = release.assets ?? [];
    if (assetName) {
      const match = assets.find((a) => a.name === assetName);
      if (match) {
        href = match.browser_download_url;
        isDirectAsset = true;
      }
    } else if (assetPattern) {
      const re = new RegExp(assetPattern);
      const match = assets.find((a) => re.test(a.name));
      if (match) {
        href = match.browser_download_url;
        isDirectAsset = true;
      }
    }
  }

  const version = release ? release.tag_name.replace(/^(android-|linux-)?v/, "v") : null;

  return (
    <a
      href={href}
      target={isDirectAsset ? undefined : "_blank"}
      rel={isDirectAsset ? undefined : "noreferrer"}
      className={className}
    >
      {children}
      {showVersion && version ? ` (${version})` : ""}
    </a>
  );
}
