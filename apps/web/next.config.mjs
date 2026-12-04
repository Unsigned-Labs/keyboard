/** @type {import('next').NextConfig} */
const nextConfig = {
  output: "export",
  experimental: {
    externalDir: true,
  },
  images: { unoptimized: true },
  webpack: (config, { isServer }) => {
    // Ignore node-specific modules in client bundles
    if (!isServer) {
      config.resolve.fallback = {
        ...config.resolve.fallback,
        fs: false,
        path: false,
        crypto: false,
      };
    }

    return config;
  },
};

export default nextConfig;
