package com.termux.app.setup;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Build;

import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.Properties;

/**
 * Installs the APK-bundled workshop files (Ubuntu rootfs + CLI agent binaries).
 *
 * <p>The Gradle task {@code downloadWorkshopBundle} fetches version-pinned upstream files into
 * {@code app/src/main/assets/workshop/} plus a {@code bundle.properties} manifest. Everything
 * here degrades gracefully: when an asset is missing (lean builds, other CPU archs) callers
 * fall back to the normal network install — nothing ever hard-fails because of the bundle.</p>
 *
 * <p>Asset layout (compressed files use the neutral {@code .tar.bin} suffix because AAPT2
 * gunzips anything ending in {@code .gz} and strips the suffix):</p>
 * <pre>
 * workshop/bundle.properties
 * workshop/rootfs/ubuntu-arm64.tar.bin
 * workshop/rootfs/ubuntu-x86_64.tar.bin
 * workshop/agents/arm64/agy.tar.bin      (inner file "antigravity" -> ~/.local/bin/agy)
 * workshop/agents/arm64/opencode.tar.bin (inner file "opencode"    -> ~/.opencode/bin/opencode)
 * workshop/agents/arm64/grok.bin        (raw binary -> ~/.grok/downloads + symlinks)
 * workshop/agents/arm64/kiro.zip        (inner kirocli/install.sh)
 * </pre>
 */
public final class WorkshopBundleInstaller {

    private static final String BUNDLE_DIR = "workshop";
    private static final String MANIFEST = "workshop/bundle.properties";

    private WorkshopBundleInstaller() {
    }

    // ------------------------------------------------------------------
    // Manifest
    // ------------------------------------------------------------------

    /** Load the bundle manifest, or null when this APK has no bundle (lean build). */
    public static Properties loadManifest(Context context) {
        try {
            AssetManager assets = context.getAssets();
            try (InputStream in = assets.open(MANIFEST)) {
                Properties props = new Properties();
                props.load(in);
                return props;
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    public static boolean hasBundle(Context context) {
        return loadManifest(context) != null;
    }

    // ------------------------------------------------------------------
    // Pure helpers (unit-tested)
    // ------------------------------------------------------------------

    /**
     * Map an Android ABI to a bundle arch, or null when nothing is bundled for it.
     * Agents ship arm64-only (test phones); the rootfs ships arm64 + x86_64 (emulator).
     */
    public static String bundleArchForAbi(String abi) {
        if ("arm64-v8a".equals(abi)) return "arm64";
        if ("x86_64".equals(abi)) return "x86_64";
        return null;
    }

    /** This device's bundle arch, or null when nothing is bundled for it. */
    public static String deviceBundleArch() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis != null) {
            for (String abi : abis) {
                String arch = bundleArchForAbi(abi);
                if (arch != null) return arch;
            }
        }
        return null;
    }

    /** Manifest key for an agent's bundled binary, or null when it has none. */
    public static String bundledAgentKey(String agentId, String arch) {
        if (!"arm64".equals(arch)) return null;
        switch (agentId) {
            case "antigravity":
                return "agent.agy.arm64";
            case "opencode":
                return "agent.opencode.arm64";
            case "grok":
                return "agent.grok.arm64";
            case "kiro":
                return "agent.kiro.arm64";
            default:
                return null;
        }
    }

    /** Manifest key for a rootfs tarball, or null when not bundled. */
    public static String bundledRootfsKey(String distro, String arch) {
        if (!"ubuntu".equals(distro)) return null;
        if ("arm64".equals(arch) || "x86_64".equals(arch)) {
            return "rootfs.ubuntu." + arch;
        }
        return null;
    }

    /** Manifest key for bundled Termux proot/proot-distro .deb packages, or null. */
    public static String bundledProotDebsKey(String arch) {
        if ("arm64".equals(arch)) return "debs.proot.arm64";
        return null;
    }

    /** Manifest key for bundled Linux arm64 Node.js + npm CLI tarball, or null. */
    public static String bundledNodeBundleKey(String arch) {
        if ("arm64".equals(arch)) return "bundle.node.npm.arm64";
        return null;
    }

    /** Manifest key for bundled Linux arm64 Hermes Agent offline archive, or null. */
    public static String bundledHermesKey(String arch) {
        if ("arm64".equals(arch)) return "assistant.hermes.arm64";
        return null;
    }

    /** True for coding agents or assistants shipped inside {@code node-npm-arm64.tar.bin}. */
    public static boolean isNodeBundledAgent(String id) {
        if (id == null) return false;
        switch (id) {
            case "claude_code":
            case "codex":
            case "kilo":
            case "github_copilot":
            case "openclaw":
                return true;
            default:
                return false;
        }
    }

    /**
     * True when the APK's bundle manifest declares an offline asset covering {@code id}
     * (either a dedicated native archive via {@link #bundledAgentKey} or the shared
     * Node/npm bundle via {@link #bundledNodeBundleKey}).
     */
    public static boolean hasOfflinePackageForAgent(Properties manifest, String id, String arch) {
        if (manifest == null || id == null || arch == null) return false;
        String directKey = bundledAgentKey(id, arch);
        if (directKey != null) {
            String asset = manifest.getProperty(directKey + ".file");
            if (asset != null && !asset.isEmpty()) return true;
        }
        if (isNodeBundledAgent(id)) {
            String nodeKey = bundledNodeBundleKey(arch);
            if (nodeKey != null) {
                String asset = manifest.getProperty(nodeKey + ".file");
                return asset != null && !asset.isEmpty();
            }
        }
        if ("hermes".equals(id)) {
            String hermesKey = bundledHermesKey(arch);
            if (hermesKey != null) {
                String asset = manifest.getProperty(hermesKey + ".file");
                return asset != null && !asset.isEmpty();
            }
        }
        return false;
    }

    /** Shell snippet extracting a rootfs tarball into a proot-distro legacy slot. */
    public static String buildRootfsExtractCommand(String tarballPath, String destDir) {
        return "mkdir -p " + shellQuote(destDir)
                + " && tar -xzpf " + shellQuote(tarballPath) + " -C " + shellQuote(destDir);
    }

    /**
     * Offline shell command (Termux host side) extracting bundled Termux {@code .deb}s and
     * installing them through {@code dpkg-wrapper --install --force-depends} so
     * {@code proot-distro} works with zero network.
     */
    public static String buildProotDebsInstallCommand(String stagedTarPath, String prefixPath) {
        String tmpDebDir = prefixPath + "/tmp/workshop-bundle/proot-debs";
        String qTar = shellQuote(stagedTarPath);
        String qDebDir = shellQuote(tmpDebDir);
        String qWrapper = shellQuote(prefixPath + "/libexec/xyzide/dpkg-wrapper");
        return "rm -rf " + qDebDir + " && mkdir -p " + qDebDir
                + " && tar -xzf " + qTar + " -C " + qDebDir
                + " && " + qWrapper + " --install --force-depends " + qDebDir + "/*.deb"
                + " && rm -rf " + qDebDir
                + " && command -v proot-distro >/dev/null 2>&1";
    }

    /**
     * Offline install snippet inside Ubuntu proot for a Node/npm-bundled CLI tool
     * ({@code claude_code}, {@code codex}, {@code kilo}, {@code github_copilot}, {@code openclaw}).
     * Extracts the shared {@code node-npm-arm64.tar.bin} bundle into {@code /usr/local} once
     * and configures pre-installed defaults (e.g. OpenClaw {@code gateway.mode=local}).
     *
     * @return shell snippet, or null when {@code id} is not in the Node/npm bundle.
     */
    public static String bundledNodeAgentInstallSnippet(String id, String stagedNodeTarPath) {
        if (!isNodeBundledAgent(id) || stagedNodeTarPath == null || stagedNodeTarPath.isEmpty()) {
            return null;
        }
        String binName;
        switch (id) {
            case "claude_code":
                binName = "claude";
                break;
            case "codex":
                binName = "codex";
                break;
            case "kilo":
                binName = "kilo";
                break;
            case "github_copilot":
                binName = "copilot";
                break;
            case "openclaw":
                binName = "openclaw";
                break;
            default:
                return null;
        }
        String qTar = shellQuote(stagedNodeTarPath);
        String marker = "/usr/local/.mobilecode_node_bundle_v1";
        String extractIfNeeded = "if [ ! -f " + marker + " ] || [ ! -x /usr/local/bin/node ] || [ ! -x /usr/local/bin/" + binName + " ]; then"
                + " mkdir -p /usr/local && tar -xzpf " + qTar + " -C /usr/local"
                + " && chmod +x /usr/local/bin/node /usr/local/bin/" + binName + " 2>/dev/null || true;"
                + " touch " + marker + ";"
                + " fi";
        String verify = "export PATH=\"/usr/local/bin:$PATH\" && (command -v " + binName + " >/dev/null 2>&1 || [ -x /usr/local/bin/" + binName + " ])";
        if ("openclaw".equals(id)) {
            String configLocal = "mkdir -p ~/.openclaw"
                    + " && (openclaw config set gateway.mode local >/dev/null 2>&1"
                    + " || [ -f ~/.openclaw/openclaw.json ]"
                    + " || printf '{\"gateway\":{\"mode\":\"local\"}}\\n' > ~/.openclaw/openclaw.json)";
            return extractIfNeeded + " && " + verify + " && " + configLocal;
        }
        return extractIfNeeded + " && " + verify;
    }

    /**
     * Directory for staged bundle files. Deliberately under {@code $PREFIX/tmp}: proot-distro
     * binds the whole {@code /data/data/<pkg>} tree into the guest, but the spelling must be
     * {@code /data/data/...} — {@code Context.getCacheDir()} spells it {@code /data/user/0/...}
     * which is NOT bound, so the guest sees "No such file or directory".
     */
    public static File stagingDir() {
        return new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/tmp/workshop-bundle");
    }

    static String shellQuote(String path) {
        return "'" + path.replace("'", "'\\''") + "'";
    }

    // ------------------------------------------------------------------
    // Asset I/O (needs a Context)
    // ------------------------------------------------------------------

    /** Copy an asset to a file, streaming so 160MB binaries never sit fully in RAM. */
    public static boolean copyAssetToFile(Context context, String assetPath, File dest) {
        try {
            dest.getParentFile().mkdirs();
            AssetManager assets = context.getAssets();
            try (InputStream in = new BufferedInputStream(assets.open(assetPath));
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                byte[] buffer = new byte[1048576];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
            return true;
        } catch (Exception e) {
            try {
                dest.delete();
            } catch (Exception ignored) {
            }
            return false;
        }
    }

    /** Verify a file against the manifest's sha256, or false when unknown. */
    public static boolean verifyManifestSha(Properties manifest, String key, File file) {
        if (manifest == null || key == null || file == null || !file.isFile()) return false;
        String expected = manifest.getProperty(key + ".sha256");
        if (expected == null || expected.isEmpty()) return false;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                byte[] buffer = new byte[1048576];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString().equalsIgnoreCase(expected.trim());
        } catch (Exception ignored) {
            return false;
        }
    }

    private static File stageManifestAsset(Context context, String key) {
        if (key == null) return null;
        Properties manifest = loadManifest(context);
        if (manifest == null) return null;
        String asset = manifest.getProperty(key + ".file");
        if (asset == null || asset.isEmpty()) return null;
        File dest = new File(stagingDir(), new File(asset).getName());
        if (dest.isFile() && verifyManifestSha(manifest, key, dest)) return dest;
        if (!copyAssetToFile(context, BUNDLE_DIR + "/" + asset, dest)) return null;
        if (!verifyManifestSha(manifest, key, dest)) {
            dest.delete();
            return null;
        }
        return dest;
    }

    /**
     * Stage a bundled rootfs tarball into the app cache (Termux home is bound inside the
     * proot guest, so the workshop shell can read it from there).
     *
     * @return the staged file, or null when not bundled / copy failed.
     */
    public static File stageBundledRootfs(Context context, String distro) {
        String arch = deviceBundleArch();
        return stageManifestAsset(context, arch == null ? null : bundledRootfsKey(distro, arch));
    }

    /** Stage bundled Termux proot/proot-distro {@code .deb} tarball, or null when not bundled. */
    public static File stageBundledProotDebs(Context context) {
        String arch = deviceBundleArch();
        return stageManifestAsset(context, arch == null ? null : bundledProotDebsKey(arch));
    }

    /** Stage bundled Linux arm64 Node.js + npm CLIs tarball, or null when not bundled. */
    public static File stageBundledNodeBundle(Context context) {
        String arch = deviceBundleArch();
        return stageManifestAsset(context, arch == null ? null : bundledNodeBundleKey(arch));
    }

    /** Stage bundled Linux arm64 Hermes Agent tarball, or null when not bundled. */
    public static File stageBundledHermes(Context context) {
        String arch = deviceBundleArch();
        return stageManifestAsset(context, arch == null ? null : bundledHermesKey(arch));
    }

    /**
     * Offline install snippet inside Ubuntu proot for the bundled Hermes Agent archive
     * ({@code uv} + standalone CPython 3.14 + pre-built {@code aarch64} wheels + repo tree).
     */
    public static String bundledHermesInstallSnippet(String stagedHermesTarPath) {
        if (stagedHermesTarPath == null || stagedHermesTarPath.isEmpty()) return null;
        String qTar = shellQuote(stagedHermesTarPath);
        return "export HERMES_HOME=\"$HOME/.hermes\""
                + " && mkdir -p \"$HERMES_HOME\" \"$HERMES_HOME/cron\" \"$HERMES_HOME/sessions\""
                + " \"$HERMES_HOME/logs\" \"$HERMES_HOME/pairing\" \"$HERMES_HOME/hooks\""
                + " \"$HERMES_HOME/image_cache\" \"$HERMES_HOME/audio_cache\" \"$HERMES_HOME/memories\""
                + " \"$HERMES_HOME/skills\" ~/.local/bin \"$HERMES_HOME/bin\""
                + " && rm -rf \"$HERMES_HOME/tools\" \"$HERMES_HOME/wheelhouse\" \"$HERMES_HOME/hermes-agent\""
                + " && tar -xzpf " + qTar + " -C \"$HERMES_HOME\""
                + " && UV_BIN=$(find \"$HERMES_HOME/tools\" -maxdepth 3 -name uv -type f | head -1)"
                + " && PY_BIN=$(find \"$HERMES_HOME/tools\" -maxdepth 3 -path '*/bin/python3.14' \\( -type f -o -type l \\) | head -1)"
                + " && [ -n \"$UV_BIN\" ] && [ -n \"$PY_BIN\" ]"
                + " && chmod +x \"$UV_BIN\" \"$PY_BIN\""
                + " && \"$UV_BIN\" venv --clear --python \"$PY_BIN\" \"$HERMES_HOME/hermes-agent/venv\""
                + " && \"$UV_BIN\" pip install --python \"$HERMES_HOME/hermes-agent/venv/bin/python\" --offline --no-index --find-links \"$HERMES_HOME/wheelhouse\" setuptools==84.1.0 wheel==0.48.0 -r \"$HERMES_HOME/reqs-linux-arm64.txt\""
                + " && \"$UV_BIN\" pip install --python \"$HERMES_HOME/hermes-agent/venv/bin/python\" --offline --no-index --no-build-isolation --no-deps -e \"$HERMES_HOME/hermes-agent\""
                + " && chmod +x \"$HERMES_HOME/hermes-agent/venv/bin/hermes\" 2>/dev/null || true"
                + " && ln -sf \"$HERMES_HOME/hermes-agent/venv/bin/hermes\" ~/.local/bin/hermes"
                + " && ln -sf \"$HERMES_HOME/hermes-agent/venv/bin/hermes\" \"$HERMES_HOME/bin/hermes\""
                + " && { [ -f \"$HERMES_HOME/.env\" ] || cp \"$HERMES_HOME/hermes-agent/.env.example\" \"$HERMES_HOME/.env\" 2>/dev/null || touch \"$HERMES_HOME/.env\"; }"
                + " && chmod 600 \"$HERMES_HOME/.env\" 2>/dev/null || true"
                + " && { [ -f \"$HERMES_HOME/config.yaml\" ] || { [ -f \"$HERMES_HOME/hermes-agent/cli-config.yaml.example\" ] && cp \"$HERMES_HOME/hermes-agent/cli-config.yaml.example\" \"$HERMES_HOME/config.yaml\"; } || true; }"
                + " && { grep -qF '$HOME/.hermes/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.local/bin:$HOME/.hermes/bin:$PATH\"' >> ~/.bashrc; }"
                + " && export PATH=\"$HOME/.local/bin:$HOME/.hermes/bin:$PATH\""
                + " && (command -v hermes >/dev/null 2>&1 || [ -x ~/.local/bin/hermes ])";
    }

    /**
     * Offline install snippet for a bundled agent binary. The tarball/zip/bin must already be
     * staged under the Termux home (visible inside the proot guest at the same path).
     *
     * @return shell command, or null when this agent has no bundle (use network install).
     */
    public static String bundledAgentInstallSnippet(String agentId, String stagedPath) {
        String q = shellQuote(stagedPath);
        switch (agentId) {
            case "antigravity":
                return "mkdir -p ~/.local/bin /usr/local/bin && rm -rf ~/.cache/agy-bundle-tmp && mkdir -p ~/.cache/agy-bundle-tmp"
                        + " && tar -xzf " + q + " -C ~/.cache/agy-bundle-tmp antigravity"
                        + " && cp ~/.cache/agy-bundle-tmp/antigravity ~/.local/bin/agy"
                        + " && chmod +x ~/.local/bin/agy && rm -rf ~/.cache/agy-bundle-tmp"
                        + " && ln -sf ~/.local/bin/agy /usr/local/bin/agy 2>/dev/null || true"
                        + " && { grep -qF '$HOME/.local/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.local/bin:$PATH\"' >> ~/.bashrc; }"
                        + " && export PATH=\"$HOME/.local/bin:/usr/local/bin:$PATH\""
                        + " && { agy install || true; } && command -v agy && { agy --version || [ -x ~/.local/bin/agy ]; }";
            case "opencode":
                return "mkdir -p ~/.opencode/bin /usr/local/bin && rm -rf ~/.cache/opencode-bundle-tmp && mkdir -p ~/.cache/opencode-bundle-tmp"
                        + " && tar -xzf " + q + " -C ~/.cache/opencode-bundle-tmp opencode"
                        + " && cp ~/.cache/opencode-bundle-tmp/opencode ~/.opencode/bin/opencode"
                        + " && chmod +x ~/.opencode/bin/opencode && rm -rf ~/.cache/opencode-bundle-tmp"
                        + " && ln -sf ~/.opencode/bin/opencode /usr/local/bin/opencode 2>/dev/null || true"
                        + " && { grep -qF '$HOME/.opencode/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.opencode/bin:$PATH\"' >> ~/.bashrc; }"
                        + " && export PATH=\"$HOME/.opencode/bin:/usr/local/bin:$PATH\""
                        + " && (command -v opencode || [ -x ~/.opencode/bin/opencode ])";
            case "grok":
                return "mkdir -p ~/.grok/downloads ~/.grok/bin /usr/local/bin"
                        + " && cp " + q + " ~/.grok/downloads/grok-linux-aarch64"
                        + " && chmod +x ~/.grok/downloads/grok-linux-aarch64"
                        + " && ln -sf ~/.grok/downloads/grok-linux-aarch64 ~/.grok/bin/grok"
                        + " && ln -sf ~/.grok/downloads/grok-linux-aarch64 ~/.grok/bin/agent"
                        + " && ln -sf ~/.grok/downloads/grok-linux-aarch64 /usr/local/bin/grok 2>/dev/null || true"
                        + " && ln -sf ~/.grok/downloads/grok-linux-aarch64 /usr/local/bin/agent 2>/dev/null || true"
                        + " && { grep -qF '$HOME/.grok/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.grok/bin:$PATH\"' >> ~/.bashrc; }"
                        + " && export PATH=\"$HOME/.grok/bin:/usr/local/bin:$PATH\""
                        + " && command -v grok && { grok --version || [ -x ~/.grok/bin/grok ]; }";
            case "kiro":
                // stagedPath = Java-extracted dir (see unzipToDir): run its inner installer.
                return "mkdir -p ~/.local/bin /usr/local/bin"
                        + " && INST=$(find " + q + " -maxdepth 3 -path '*kirocli/install.sh' | head -1);"
                        + " [ -n \"$INST\" ] && chmod +x \"$INST\""
                        + " && KIRO_CLI_SKIP_SETUP=1 bash \"$INST\";"
                        + " { [ -x ~/.local/bin/kiro-cli ] && ln -sf ~/.local/bin/kiro-cli /usr/local/bin/kiro-cli 2>/dev/null; } || true;"
                        + " { grep -qF '$HOME/.local/bin' ~/.bashrc 2>/dev/null || echo 'export PATH=\"$HOME/.local/bin:$PATH\"' >> ~/.bashrc; };"
                        + " export PATH=\"$HOME/.local/bin:/usr/local/bin:$PATH\";"
                        + " command -v kiro-cli";
            default:
                return null;
        }
    }

    /**
     * Stage a bundled agent file into the app cache.
     *
     * @return the staged file, or null when not bundled / copy or checksum failed.
     */
    public static File stageBundledAgent(Context context, String agentId) {
        String arch = deviceBundleArch();
        return stageManifestAsset(context, arch == null ? null : bundledAgentKey(agentId, arch));
    }

    /**
     * Unzip a file with plain Java (the minimal Ubuntu rootfs has no {@code unzip} binary).
     * Skips directory traversal attacks.
     *
     * @return true when at least one entry was extracted.
     */
    public static boolean unzipToDir(File zip, File destDir) {
        boolean extracted = false;
        try {
            destDir.mkdirs();
            String canonicalDest = destDir.getCanonicalPath();
            try (java.util.zip.ZipInputStream zin = new java.util.zip.ZipInputStream(
                    new BufferedInputStream(new FileInputStream(zip)))) {
                java.util.zip.ZipEntry entry;
                byte[] buffer = new byte[262144];
                while ((entry = zin.getNextEntry()) != null) {
                    File out = new File(destDir, entry.getName());
                    if (!out.getCanonicalPath().startsWith(canonicalDest + File.separator)
                            && !out.getCanonicalPath().equals(canonicalDest)) {
                        zin.closeEntry();
                        continue;
                    }
                    if (entry.isDirectory()) {
                        out.mkdirs();
                    } else {
                        out.getParentFile().mkdirs();
                        try (OutputStream outStream = new BufferedOutputStream(new FileOutputStream(out))) {
                            int read;
                            while ((read = zin.read(buffer)) != -1) {
                                outStream.write(buffer, 0, read);
                            }
                        }
                        extracted = true;
                    }
                    zin.closeEntry();
                }
            }
        } catch (Exception ignored) {
            return false;
        }
        return extracted;
    }
}
