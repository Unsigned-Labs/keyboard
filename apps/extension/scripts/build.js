/* eslint-disable @typescript-eslint/no-require-imports */
const { execFileSync } = require("child_process");
const fs = require("fs-extra");
const path = require("path");
const webpack = require("webpack");
const TsconfigPathsPlugin = require("tsconfig-paths-webpack-plugin");
const MiniCssExtractPlugin = require("mini-css-extract-plugin");
const { registryConfig, withRegistryPermissions } = require("./registry-config");

const rootDir = path.join(__dirname, "..");
const srcDir = path.join(rootDir, "src");
const outputDir = path.join(rootDir, "unpacked");

fs.emptyDirSync(outputDir);

const isProd = process.env.NODE_ENV !== "development";
const registry = registryConfig(process.env);

const createWebpackConfig = (browser) => ({
  mode: isProd ? "production" : "development",
  entry: {
    background: path.join(srcDir, "background.ts"),
    content: path.join(srcDir, "content.tsx"),
    popup: path.join(srcDir, "popup.tsx"),
    options: path.join(srcDir, "options.tsx"),
    globals: path.join(srcDir, "styles", "globals.css"),
  },
  output: {
    path: path.join(outputDir, browser),
    filename: "[name].js",
    webassemblyModuleFilename: "[hash].wasm",
  },
  experiments: {
    asyncWebAssembly: true,
  },
  module: {
    rules: [
      {
        test: /\.tsx?$/,
        use: [
          {
            loader: "ts-loader",
            options: {
              transpileOnly: true,
              experimentalWatchApi: true,
              configFile: path.resolve(__dirname, "..", "tsconfig.json"),
            },
          },
        ],
        exclude: /node_modules/,
      },
      {
        test: /\.css$/,
        use: [
          MiniCssExtractPlugin.loader,
          "css-loader",
          {
            loader: "postcss-loader",
            options: {
              postcssOptions: {
                plugins: [
                  require("@tailwindcss/postcss")({
                    config: path.resolve(__dirname, "..", "tailwind.config.ts"),
                  }),
                  require("autoprefixer"),
                ],
              },
            },
          },
        ],
      },
      {
        test: /\.(png|jpe?g|gif|svg)$/i,
        type: "asset/resource",
        generator: {
          filename: "assets/[name][ext]",
        },
      },
      {
        test: /\.wasm$/,
        type: "javascript/auto",
        loader: "arraybuffer-loader",
      },
    ],
  },
  resolve: {
    extensions: [".tsx", ".ts", ".js"],
    plugins: [new TsconfigPathsPlugin({ configFile: path.resolve(__dirname, "..", "tsconfig.json") })],
    alias: {
      "@": srcDir,
      react: path.resolve(__dirname, "..", "node_modules", "react"),
      "react-dom": path.resolve(__dirname, "..", "node_modules", "react-dom"),
    },
  },
  plugins: [
    new webpack.ProvidePlugin({
      React: "react",
    }),
    new webpack.DefinePlugin({
      __REGISTRY_TEST_URL__: JSON.stringify(registry.testUrl),
      __PRODUCTION__: JSON.stringify(registry.production),
    }),
    new MiniCssExtractPlugin({
      filename: "globals.css",
    }),
  ],
  stats: "minimal",
  devtool: isProd ? false : "source-map",
});

function runWebpack(browser) {
  return new Promise((resolve, reject) => {
    webpack(createWebpackConfig(browser), (err, stats) => {
      if (err || stats?.hasErrors()) {
        const msg = err ? err.message : stats.toString({ chunks: false, colors: false });
        console.error(err || stats.toString({ chunks: false, colors: true }));
        reject(err || new Error(`Webpack build failed for ${browser}: ${msg}`));
      } else {
        console.log(stats.toString({ chunks: false, colors: true }));
        resolve();
      }
    });
  });
}

function copyExtensionFiles(browser) {
  fs.copySync(path.join(srcDir, "icons"), path.join(outputDir, browser, "icons"));
  const filesToCopy = [
    { src: path.join(srcDir, "popup.html"), dest: path.join(outputDir, browser, "popup.html") },
    { src: path.join(srcDir, "options.html"), dest: path.join(outputDir, browser, "options.html") },
  ];
  const manifest = fs.readJsonSync(path.join(srcDir, `manifest.${browser}.json`));
  fs.writeJsonSync(path.join(outputDir, browser, "manifest.json"), withRegistryPermissions(manifest, registry), { spaces: 2 });

  filesToCopy.forEach(({ src, dest }) => {
    if (fs.existsSync(src)) {
      fs.copySync(src, dest);
      console.log(`Copied ${src} to ${dest}`);
    } else {
      console.warn(`Warning: ${src} does not exist. Skipping copy.`);
    }
  });
}

// Bundled packs and their index.json from packtool, the one index builder every platform uses,
// built from the default packs in $UNSIGNED_PACK_SOURCES (outside git; see docs/packs.md).
function copyPacks(browser) {
  const dest = path.join(outputDir, browser, "packs");
  fs.removeSync(dest);
  execFileSync("cargo", [
    "run", "--quiet", "--release", "--manifest-path", path.join(rootDir, "..", "..", "crates", "packtool", "Cargo.toml"), "--",
    "build", dest, "--platform", "extension",
  ], { stdio: "inherit" });
  execFileSync("python3", [
    path.join(rootDir, "..", "..", "tools", "generate-android-languages.py"), "--json", path.join(outputDir, browser, "languages.json"),
  ], { stdio: "inherit", env: { ...process.env, PYTHONDONTWRITEBYTECODE: "1" } });
  fs.copySync(
    path.join(rootDir, "node_modules", "@unsigned", "transliterator-wasm", "transliterator_wasm_bg.wasm"),
    path.join(outputDir, browser, "transliterator_wasm_bg.wasm")
  );
}

async function build() {
  try {
    await runWebpack("chrome");
    copyExtensionFiles("chrome");
    copyPacks("chrome");
    await runWebpack("firefox");
    copyExtensionFiles("firefox");
    copyPacks("firefox");
    console.log("Build process completed successfully.");
  } catch (error) {
    console.error("Build process failed:", error);
    process.exit(1);
  }
}

build();
