#!/usr/bin/env python3
"""
Builds a self-contained offline Linux arm64 Node.js + global npm CLI tools tarball
(extractable directly into /usr/local inside Ubuntu proot) for MobileCode.

Included packages:
  - Node.js (v24.23.0 linux-arm64: node, npm, npx, corepack)
  - openclaw@latest
  - @anthropic-ai/claude-code
  - @openai/codex
  - @kilocode/cli
  - @github/copilot

Cross-platform safe on Windows/macOS/Linux: creates real POSIX symlinks and
0755 execute bits directly inside the output gzipped tar archive.
"""

from __future__ import annotations

import argparse
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import urllib.request
from pathlib import Path

NODE_VERSION = "v24.23.0"
NODE_TARBALL_NAME = f"node-{NODE_VERSION}-linux-arm64.tar.gz"
NODE_TARBALL_URL = f"https://nodejs.org/dist/{NODE_VERSION}/{NODE_TARBALL_NAME}"

NPM_PACKAGES = [
    "openclaw@latest",
    "@anthropic-ai/claude-code",
    "@openai/codex",
    "@kilocode/cli",
    "@github/copilot",
]

# Foreign platform tokens matched against path segments (e.g. package folder
# names or prebuilds/<plat>-<arch> subdirs) never used on Ubuntu glibc aarch64.
FOREIGN_EXACT_SEGMENTS = {
    "darwin",
    "win32",
    "windows",
    "darwin-arm64",
    "darwin-x64",
    "darwin-x64-baseline",
    "darwin-universal",
    "linux-x64",
    "linux-x64-gnu",
    "linux-x64-musl",
    "linux-x64-android",
    "linux-arm64-musl",
    "linux-arm64-android",
    "linux-arm",
    "linux-ia32",
    "linuxmusl-x64",
    "linuxmusl-arm64",
    "win32-x64",
    "win32-x64-msvc",
    "win32-arm64",
    "win32-arm64-msvc",
    "win32-ia32",
    "win32-ia32-msvc",
    "windows-x64",
    "windows-arm64",
    "android-arm",
    "android-arm-eabi",
    "android-arm64",
    "android-x64",
}

FOREIGN_SUFFIXES = (
    "-darwin-arm64",
    "-darwin-x64",
    "-darwin-x64-baseline",
    "-darwin-universal",
    "-win32-arm64",
    "-win32-arm64-msvc",
    "-win32-x64",
    "-win32-x64-msvc",
    "-win32-ia32",
    "-win32-ia32-msvc",
    "-windows-x64",
    "-windows-x64-baseline",
    "-windows-arm64",
    "-linux-x64",
    "-linux-x64-baseline",
    "-linux-x64-gnu",
    "-linux-x64-musl",
    "-linux-x64-baseline-musl",
    "-linux-arm64-musl",
    "-linux-x64-android",
    "-linux-arm64-android",
    "-linuxmusl-x64",
    "-linuxmusl-arm64",
    "-linux-arm",
    "-linux-arm-gnueabihf",
    "-linux-ia32",
    "-linux-loong64",
    "-linux-mips64el",
    "-linux-ppc64",
    "-linux-riscv64",
    "-linux-s390x",
    "-freebsd-arm64",
    "-freebsd-x64",
    "-openbsd-arm64",
    "-openbsd-x64",
    "-netbsd-arm64",
    "-netbsd-x64",
    "-sunos-x64",
    "-aix-ppc64",
    "-openharmony-arm64",
    "-android-arm",
    "-android-arm-eabi",
    "-android-arm64",
    "-android-x64",
)


def download_if_needed(url: str, dest: Path) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.exists() and dest.stat().st_size > 1_000_000:
        print(f"[node-bundle] Using cached {dest}")
        return dest
    tmp = dest.with_suffix(dest.suffix + ".part")
    print(f"[node-bundle] Downloading {url} -> {dest}")
    req = urllib.request.Request(url, headers={"User-Agent": "MobileCode-Builder/1.0"})
    with urllib.request.urlopen(req, timeout=180) as resp, open(tmp, "wb") as out:
        shutil.copyfileobj(resp, out, length=1024 * 256)
    tmp.replace(dest)
    return dest


def run_npm_install(stage_dir: Path, force_refresh: bool) -> Path:
    stage_dir.mkdir(parents=True, exist_ok=True)
    nm = stage_dir / "node_modules"
    marker = stage_dir / ".mobilecode_glibc_arm64_ready"
    if nm.exists() and marker.exists() and not force_refresh:
        print(f"[node-bundle] Reusing staged npm tree at {stage_dir}")
        return nm

    npm_bin = shutil.which("npm.cmd") or shutil.which("npm")
    if not npm_bin:
        raise RuntimeError("npm executable not found on PATH")

    # Ensure clean package.json so npm treats stage_dir as the install root.
    pkg_json = stage_dir / "package.json"
    if not pkg_json.exists():
        pkg_json.write_text('{"name":"mobilecode-offline-bundle","private":true}\n', encoding="utf-8")

    cmd = [
        npm_bin,
        "install",
        "--prefix",
        str(stage_dir),
        "--os=linux",
        "--cpu=arm64",
        "--libc=glibc",
        "--no-audit",
        "--no-fund",
        "--ignore-scripts",
        *NPM_PACKAGES,
    ]
    print(f"[node-bundle] Running: {' '.join(cmd)}")
    subprocess.run(cmd, check=True)
    marker.write_text("ok\n", encoding="utf-8")
    return nm


def is_foreign_rel_path(rel_posix: str) -> bool:
    if rel_posix == ".bin" or rel_posix.startswith(".bin/"):
        return True
    for seg in rel_posix.lower().split("/"):
        if not seg:
            continue
        if seg in FOREIGN_EXACT_SEGMENTS or seg.endswith(FOREIGN_SUFFIXES):
            return True
    return False


def is_executable_payload(path: Path) -> bool:
    if path.suffix.lower() in (".cmd", ".ps1", ".bat", ".exe", ".dll"):
        return False
    if path.suffix.lower() in (".node", ".so"):
        return True
    try:
        with open(path, "rb") as f:
            head = f.read(8)
        return head.startswith(b"#!") or head.startswith(b"\x7fELF")
    except OSError:
        return False


def resolve_pkg_bins(node_modules: Path) -> dict[str, str]:
    """Return map of binary_name -> path relative to /usr/local/lib/node_modules/."""
    bins: dict[str, str] = {}
    top_pkgs = [
        "openclaw",
        "@openai/codex",
        "@kilocode/cli",
        "@github/copilot",
        "@anthropic-ai/claude-code",
    ]
    for pkg in top_pkgs:
        pkg_dir = node_modules / Path(*pkg.split("/"))
        pj_file = pkg_dir / "package.json"
        if not pj_file.exists():
            raise RuntimeError(f"Missing package in stage dir: {pj_file}")
        data = json.loads(pj_file.read_text(encoding="utf-8"))
        pkg_bin = data.get("bin")

        # Claude Code's package.json defaults bin to a Windows placeholder on host OS;
        # prefer the native linux-arm64 binary if downloaded, otherwise cli-wrapper.cjs.
        if pkg == "@anthropic-ai/claude-code":
            native_claude = node_modules / "@anthropic-ai" / "claude-code-linux-arm64" / "claude"
            if native_claude.exists():
                bins["claude"] = "@anthropic-ai/claude-code-linux-arm64/claude"
                continue
            wrapper = pkg_dir / "cli-wrapper.cjs"
            if wrapper.exists():
                bins["claude"] = "@anthropic-ai/claude-code/cli-wrapper.cjs"
                continue

        if isinstance(pkg_bin, str):
            name = pkg.split("/")[-1]
            bins[name] = f"{pkg}/{pkg_bin.lstrip('./')}"
        elif isinstance(pkg_bin, dict):
            for bname, rel in pkg_bin.items():
                bins[bname] = f"{pkg}/{rel.lstrip('./')}"

    # Fix @kilocode/cli Linux binary target if package bin points at wrapper vs native ELF
    kilo_native = node_modules / "@kilocode" / "cli-linux-arm64" / "bin" / "kilo"
    kilo_wrapper = node_modules / "@kilocode" / "cli" / "bin" / "kilo"
    if kilo_wrapper.exists():
        bins["kilo"] = "@kilocode/cli/bin/kilo"
        bins["kilocode"] = "@kilocode/cli/bin/kilo"
    elif kilo_native.exists():
        bins["kilo"] = "@kilocode/cli-linux-arm64/bin/kilo"
        bins["kilocode"] = "@kilocode/cli-linux-arm64/bin/kilo"

    # Codex uses node wrapper bin/codex.js -> @openai/codex-linux-arm64
    return bins


def build_tarball(node_tarball: Path, node_modules: Path, out_tar: Path) -> None:
    bins = resolve_pkg_bins(node_modules)
    print(f"[node-bundle] Resolving CLI bins: {bins}")

    out_tar.parent.mkdir(parents=True, exist_ok=True)
    tmp_out = out_tar.with_suffix(".tmp")

    bin_targets = set(bins.values())
    seen_paths: set[str] = set()
    file_count = 0

    with tarfile.open(tmp_out, "w:gz", compresslevel=6) as out_tf:
        # 1. Copy Node.js runtime (bin/node, bin/npm, bin/npx, lib/node_modules/npm, include, share)
        with tarfile.open(node_tarball, "r:gz") as ntf:
            prefix = f"node-{NODE_VERSION}-linux-arm64/"
            for member in ntf:
                name = member.name
                if not name.startswith(prefix):
                    continue
                rel = name[len(prefix):]
                if not rel or rel.endswith("/."):
                    continue
                # Strip docs/manpages/headers to keep APK size leaner while preserving runtime + npm
                if rel.startswith("share/doc/") or rel.startswith("share/man/") or rel.startswith("include/"):
                    continue
                new_member = tarfile.TarInfo(name=rel)
                new_member.type = member.type
                new_member.mode = member.mode
                new_member.size = member.size
                new_member.mtime = 0
                new_member.uid = 0
                new_member.gid = 0
                new_member.uname = "root"
                new_member.gname = "root"
                if member.issym() or member.islnk():
                    new_member.linkname = member.linkname
                    out_tf.addfile(new_member)
                elif member.isreg():
                    fobj = ntf.extractfile(member)
                    out_tf.addfile(new_member, fobj)
                else:
                    out_tf.addfile(new_member)
                seen_paths.add(rel.rstrip("/"))
                file_count += 1

        # 2. Add staged npm packages under lib/node_modules/
        nm_str = str(node_modules)
        for root, dirs, files in os.walk(nm_str):
            root_path = Path(root)
            rel_dir = root_path.relative_to(node_modules).as_posix()
            if rel_dir == ".":
                rel_dir = ""

            # Prune foreign OS directories early
            kept_dirs = []
            for d in sorted(dirs):
                sub_rel = f"{rel_dir}/{d}" if rel_dir else d
                if not is_foreign_rel_path(sub_rel):
                    kept_dirs.append(d)
            dirs[:] = kept_dirs

            for fname in sorted(files):
                # Strip Windows wrapper files and noisy source maps/docs
                low = fname.lower()
                if low.endswith((".cmd", ".ps1", ".bat", ".exe", ".map")):
                    continue
                fpath = root_path / fname
                rel_nm = f"{rel_dir}/{fname}" if rel_dir else fname
                if is_foreign_rel_path(rel_nm):
                    continue
                arc_path = f"lib/node_modules/{rel_nm}"
                if arc_path in seen_paths:
                    continue

                ti = tarfile.TarInfo(name=arc_path)
                st = fpath.stat()
                ti.size = st.st_size
                ti.mtime = 0
                ti.uid = 0
                ti.gid = 0
                ti.uname = "root"
                ti.gname = "root"
                if rel_nm in bin_targets or is_executable_payload(fpath):
                    ti.mode = 0o755
                else:
                    ti.mode = 0o644

                with open(fpath, "rb") as f:
                    out_tf.addfile(ti, f)
                seen_paths.add(arc_path)
                file_count += 1

        # 3. Create POSIX symlinks in bin/<cli> -> ../lib/node_modules/<target>
        for bname, rel_target in sorted(bins.items()):
            arc_link = f"bin/{bname}"
            if arc_link in seen_paths:
                continue
            target_check = node_modules / Path(*rel_target.split("/"))
            if not target_check.exists():
                raise RuntimeError(f"Symlink target missing for {bname}: {target_check}")
            sym = tarfile.TarInfo(name=arc_link)
            sym.type = tarfile.SYMTYPE
            sym.linkname = f"../lib/node_modules/{rel_target}"
            sym.mode = 0o777
            sym.mtime = 0
            sym.uid = 0
            sym.gid = 0
            sym.uname = "root"
            sym.gname = "root"
            out_tf.addfile(sym)
            seen_paths.add(arc_link)
            file_count += 1

    tmp_out.replace(out_tar)
    size_mb = out_tar.stat().st_size / (1024 * 1024)
    print(f"[node-bundle] Built {out_tar} ({file_count} entries, {size_mb:.1f} MiB)")


def main() -> int:
    parser = argparse.ArgumentParser(description="Build MobileCode Linux arm64 Node+NPM bundle")
    parser.add_argument("--output", required=True, help="Output .tar.bin path")
    parser.add_argument("--cache-dir", required=True, help="Cache directory for downloads and npm staging")
    parser.add_argument("--refresh", action="store_true", help="Force fresh npm install")
    args = parser.parse_args()

    cache_dir = Path(args.cache_dir)
    node_tar = download_if_needed(NODE_TARBALL_URL, cache_dir / NODE_TARBALL_NAME)
    node_modules = run_npm_install(cache_dir / "npm-stage", force_refresh=args.refresh)
    build_tarball(node_tar, node_modules, Path(args.output))
    return 0


if __name__ == "__main__":
    sys.exit(main())
