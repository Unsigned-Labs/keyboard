import type { Metadata } from "next";
import "./globals.css";
import Header from "@/components/app/shared/Header";
import Footer from "@/components/app/shared/Footer";

const title = "Keyboard by Unsigned";
const description = "Offline keyboard for Indian languages and English, powered by installable language packs.";
const socialImage = {
  url: "/keyboard-social.png",
  width: 1200,
  height: 630,
  alt: "Keyboard by Unsigned mark: ᚒ",
};

export const metadata: Metadata = {
  metadataBase: new URL("https://keyboard.unsigned.in"),
  title,
  description,
  icons: { icon: { url: "/keyboard-icon.svg", type: "image/svg+xml", sizes: "any" } },
  openGraph: { type: "website", title, description, images: [socialImage] },
  twitter: { card: "summary_large_image", title, description, images: [socialImage] },
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en">
      <body className="antialiased flex flex-col min-h-screen">
        <a href="#main-content" className="sr-only focus:not-sr-only focus:absolute focus:z-50 focus:bg-background focus:p-3">Skip to content</a>
        <Header />
        <main id="main-content" className="flex-grow">{children}</main>
        <Footer />
      </body>
    </html>
  );
}
