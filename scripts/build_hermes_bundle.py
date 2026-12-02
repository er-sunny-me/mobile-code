#!/usr/bin/env python3
"""
Builds a self-contained offline Linux arm64 Hermes Agent bundle tarball
(extractable directly into $HOME/.hermes inside Ubuntu proot) for MobileCode.

Included payloads:
  - tools/uv-0.13.5-aarch64-unknown-linux-gnu/{uv,uvx}
  - tools/python-3.14.9+20261021-aarch64-unknown-linux-gnu/... (standalone CPython 3.14)
  - hermes-agent/... (NousResearch/hermes-agent runtime tree, excluding tests/apps/website/.git)
  - wheelhouse/*.whl (all 75 locked Linux arm64 cp314 wheels + setuptools + wheel)
  - reqs-linux-arm64.txt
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
import zipfile
from pathlib import Path

from packaging.requirements import Requirement

HERMES_REPO_URL = "https://github.com/NousResearch/hermes-agent.git"
EXCLUDED_TOP_DIRS = {".git", ".github", "tests", "apps", "website", "__pycache__", ".pytest_cache"}

LINUX_ARM64_ENV = {
    "sys_platform": "linux",
    "platform_system": "Linux",
    "platform_machine": "aarch64",
    "platform_release": "6.1.0",
    "platform_version": "#1 SMP",
    "os_name": "posix",
    "python_version": "3.14",
    "python_full_version": "3.14.9",
    "implementation_name": "cpython",
    "implementation_version": "3.14.9",
    "platform_python_implementation": "CPython",
}


def download_file(url: str, dest: Path, min_bytes: int = 100_000) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    if dest.exists() and dest.stat().st_size >= min_bytes:
        print(f"[hermes-bundle] Using cached {dest}")
        return dest
    tmp = dest.with_suffix(dest.suffix + ".part")
    print(f"[hermes-bundle] Downloading {url} -> {dest}")
    req = urllib.request.Request(url, headers={"User-Agent": "MobileCode-Builder/1.0"})
    with urllib.request.urlopen(req, timeout=240) as resp, open(tmp, "wb") as out:
        shutil.copyfileobj(resp, out, length=1024 * 256)
    tmp.replace(dest)
    return dest


def ensure_repo(repo_dir: Path, force_refresh: bool) -> Path:
    if repo_dir.exists() and (repo_dir / "pyproject.toml").exists():
        if force_refresh and (repo_dir / ".git").exists():
            print("[hermes-bundle] Pulling latest hermes-agent ...")
            subprocess.run(["git", "-C", str(repo_dir), "pull", "--ff-only"], check=False)
        else:
            print(f"[hermes-bundle] Reusing repo checkout at {repo_dir}")
        return repo_dir
    if repo_dir.exists():
        shutil.rmtree(repo_dir)
    repo_dir.parent.mkdir(parents=True, exist_ok=True)
    print(f"[hermes-bundle] Cloning {HERMES_REPO_URL} -> {repo_dir}")
    subprocess.run(
        ["git", "clone", "--depth", "1", HERMES_REPO_URL, str(repo_dir)],
        stdin=subprocess.DEVNULL,
        check=True,
    )
    return repo_dir


def ensure_host_uv(cache_dir: Path, win_uv_url: str) -> Path:
    if sys.platform == "win32":
        uv_exe = cache_dir / "win-uv" / "uv.exe"
        if uv_exe.exists():
            return uv_exe
        zip_path = download_file(win_uv_url, cache_dir / "uv-win.zip")
        (cache_dir / "win-uv").mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(zip_path) as zf:
            zf.extractall(cache_dir / "win-uv")
        for candidate in (cache_dir / "win-uv").rglob("uv.exe"):
            if candidate != uv_exe:
                shutil.move(str(candidate), str(uv_exe))
            break
        if not uv_exe.exists():
            raise RuntimeError("uv.exe not found after extracting win-uv zip")
        return uv_exe
    host_uv = shutil.which("uv")
    if not host_uv:
        raise RuntimeError("uv executable not found on non-Windows host")
    return Path(host_uv)


def export_linux_arm64_reqs(uv_exe: Path, repo_dir: Path, out_req: Path, force_refresh: bool) -> Path:
    if out_req.exists() and out_req.stat().st_size > 200 and not force_refresh:
        print(f"[hermes-bundle] Reusing exported requirements at {out_req}", flush=True)
        return out_req
    raw_req = out_req.with_name("reqs-all.txt")
    subprocess.run(
        [
            str(uv_exe),
            "export",
            "--frozen",
            "--offline",
            "--no-progress",
            "--no-dev",
            "--no-hashes",
            "--no-emit-project",
            "-o",
            str(raw_req),
        ],
        cwd=str(repo_dir),
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=True,
    )
    filtered: list[str] = []
    for raw in raw_req.read_text(encoding="utf-8").splitlines():
        line = raw.split("#")[0].strip()
        if not line or line.startswith("-"):
            continue
        req = Requirement(line)
        if req.marker is None or req.marker.evaluate(LINUX_ARM64_ENV):
            spec = req.name
            if req.extras:
                spec += "[" + ",".join(sorted(req.extras)) + "]"
            if req.url:
                spec += f" @ {req.url}"
            elif req.specifier:
                spec += str(req.specifier)
            filtered.append(spec)
    out_req.write_text("\n".join(filtered) + "\n", encoding="utf-8")
    print(f"[hermes-bundle] Exported {len(filtered)} Linux arm64 py3.14 requirements", flush=True)
    return out_req


def ensure_wheelhouse(req_file: Path, wheel_dir: Path, build_requires: list[str], force_refresh: bool) -> Path:
    marker = wheel_dir / ".ready"
    existing_wheels = list(wheel_dir.glob("*.whl")) if wheel_dir.exists() else []
    if (marker.exists() or len(existing_wheels) >= 75) and existing_wheels and not force_refresh:
        print(f"[hermes-bundle] Reusing wheelhouse at {wheel_dir} ({len(existing_wheels)} wheels)", flush=True)
        return wheel_dir
    wheel_dir.mkdir(parents=True, exist_ok=True)
    cmd = [
        sys.executable,
        "-m",
        "pip",
        "download",
        "--disable-pip-version-check",
        "--dest",
        str(wheel_dir),
        "--no-deps",
        "--python-version",
        "3.14",
        "--implementation",
        "cp",
        "--abi",
        "cp314",
        "--platform",
        "manylinux_2_39_aarch64",
        "--platform",
        "manylinux_2_28_aarch64",
        "--platform",
        "manylinux_2_17_aarch64",
        "--platform",
        "manylinux2014_aarch64",
        "--platform",
        "linux_aarch64",
        "--only-binary=:all:",
        "-r",
        str(req_file),
        *build_requires,
    ]
    print("[hermes-bundle] Downloading pre-built Linux arm64 cp314 wheels ...", flush=True)
    subprocess.run(cmd, stdin=subprocess.DEVNULL, check=True)
    marker.write_text("ok\n", encoding="utf-8")
    return wheel_dir


def add_regular_file(out_tf: tarfile.TarFile, arcname: str, src_path: Path, mode: int) -> None:
    ti = tarfile.TarInfo(name=arcname)
    ti.size = src_path.stat().st_size
    ti.mode = mode
    ti.mtime = 0
    ti.uid = 0
    ti.gid = 0
    ti.uname = "root"
    ti.gname = "root"
    with open(src_path, "rb") as f:
        out_tf.addfile(ti, f)


def build_tarball(
    repo_dir: Path,
    uv_tar: Path,
    uv_version: str,
    py_tar: Path,
    py_version: str,
    wheel_dir: Path,
    req_file: Path,
    out_tar: Path,
) -> None:
    out_tar.parent.mkdir(parents=True, exist_ok=True)
    tmp_out = out_tar.with_suffix(".tmp")
    uv_prefix = f"tools/uv-{uv_version}-aarch64-unknown-linux-gnu"
    py_prefix = f"tools/python-{py_version}-aarch64-unknown-linux-gnu"
    seen: set[str] = set()
    entry_count = 0

    def emit_tar_copy(src_tf: tarfile.TarFile, target_prefix: str, strip_first_dir: bool) -> None:
        nonlocal entry_count
        for member in src_tf:
            rel = member.name.lstrip("./")
            if not rel:
                continue
            if strip_first_dir and "/" in rel:
                rel = rel.split("/", 1)[1]
            elif strip_first_dir:
                continue
            if not rel:
                continue
            arc = f"{target_prefix}/{rel}".rstrip("/")
            if arc in seen:
                continue
            ni = tarfile.TarInfo(name=arc)
            ni.type = member.type
            ni.mode = member.mode
            ni.size = member.size
            ni.mtime = 0
            ni.uid = 0
            ni.gid = 0
            ni.uname = "root"
            ni.gname = "root"
            if member.issym() or member.islnk():
                ni.linkname = member.linkname
                out_tf.addfile(ni)
            elif member.isreg():
                fobj = src_tf.extractfile(member)
                out_tf.addfile(ni, fobj)
            else:
                out_tf.addfile(ni)
            seen.add(arc)
            entry_count += 1

    with tarfile.open(tmp_out, "w:gz", compresslevel=6) as out_tf:
        # 1. Linux arm64 uv binary
        with tarfile.open(uv_tar, "r:gz") as utf:
            for m in utf:
                if not m.isreg():
                    continue
                bname = Path(m.name).name
                if bname in ("uv", "uvx"):
                    arc = f"{uv_prefix}/{bname}"
                    ni = tarfile.TarInfo(name=arc)
                    ni.size = m.size
                    ni.mode = 0o755
                    ni.mtime = 0
                    ni.uid = 0
                    ni.gid = 0
                    ni.uname = "root"
                    ni.gname = "root"
                    out_tf.addfile(ni, utf.extractfile(m))
                    seen.add(arc)
                    entry_count += 1

        # 2. Linux arm64 standalone CPython 3.14
        with tarfile.open(py_tar, "r:gz") as ptf:
            emit_tar_copy(ptf, py_prefix, strip_first_dir=True)

        # 3. Hermes Agent runtime source checkout (preserving skills, locales, plugins, templates)
        for root, dirs, files in os.walk(repo_dir):
            root_path = Path(root)
            rel_dir = root_path.relative_to(repo_dir).as_posix()
            if rel_dir == ".":
                rel_dir = ""
            dirs[:] = sorted(
                d for d in dirs
                if d not in ("__pycache__", ".pytest_cache")
                and not (rel_dir == "" and d in EXCLUDED_TOP_DIRS)
            )
            for fname in sorted(files):
                if fname.endswith((".pyc", ".pyo")):
                    continue
                fpath = root_path / fname
                rel_file = f"{rel_dir}/{fname}" if rel_dir else fname
                arc = f"hermes-agent/{rel_file}"
                if arc in seen:
                    continue
                mode = 0o755 if fname.endswith(".sh") else 0o644
                add_regular_file(out_tf, arc, fpath, mode)
                seen.add(arc)
                entry_count += 1

        # 4. Wheelhouse + filtered requirements list
        for whl in sorted(wheel_dir.glob("*.whl")):
            arc = f"wheelhouse/{whl.name}"
            if arc not in seen:
                add_regular_file(out_tf, arc, whl, 0o644)
                seen.add(arc)
                entry_count += 1
        add_regular_file(out_tf, "reqs-linux-arm64.txt", req_file, 0o644)
        entry_count += 1

    tmp_out.replace(out_tar)
    mb = out_tar.stat().st_size / (1024 * 1024)
    print(f"[hermes-bundle] Built {out_tar} ({entry_count} entries, {mb:.1f} MiB)")


def main() -> int:
    parser = argparse.ArgumentParser(description="Build MobileCode Linux arm64 Hermes Agent bundle")
    parser.add_argument("--output", required=True, help="Output hermes-arm64.tar.bin path")
    parser.add_argument("--cache-dir", required=True, help="Cache directory for repo, python, uv, wheels")
    parser.add_argument("--refresh", action="store_true", help="Pull latest repo and refresh wheels")
    args = parser.parse_args()

    cache_dir = Path(args.cache_dir).resolve()
    repo_dir = ensure_repo(cache_dir / "hermes-agent", args.refresh)
    lock = json.loads((repo_dir / "pm" / "lock.json").read_text(encoding="utf-8"))
    uv_meta = lock["packages"]["uv"]
    py_meta = lock["packages"]["python"]
    uv_version = uv_meta["version"]
    py_version = py_meta["version"]
    uv_url = uv_meta["artifacts"]["linux-arm64"]["url"]
    py_url = py_meta["artifacts"]["linux-arm64"]["url"]
    win_uv_url = uv_meta["artifacts"]["win32-x64"]["url"]

    uv_exe = ensure_host_uv(cache_dir, win_uv_url)
    uv_tar = download_file(uv_url, cache_dir / f"uv-{uv_version}-linux-arm64.tar.gz")
    py_tar = download_file(py_url, cache_dir / f"python-{py_version}-linux-arm64.tar.gz")
    req_file = export_linux_arm64_reqs(uv_exe, repo_dir, cache_dir / "reqs-linux-arm64.txt", args.refresh)
    wheel_dir = ensure_wheelhouse(
        req_file,
        cache_dir / "wheelhouse",
        ["setuptools==84.1.0", "wheel==0.48.0"],
        args.refresh,
    )
    build_tarball(
        repo_dir,
        uv_tar,
        uv_version,
        py_tar,
        py_version,
        wheel_dir,
        req_file,
        Path(args.output).resolve(),
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
