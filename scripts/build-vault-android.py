#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Stage and build Xime's Android vault JNI bridge. Python 3.11+, Git, Cargo and the NDK."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

SDK = "https://github.com/bitwarden/sdk-internal.git"
REV = "69320d32075c0dc27a893e35ecaecbc7671b3e7e"
NDK = "29.0.14206865"
ABI = {
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "armv7-linux-androideabi",
    "x86": "i686-linux-android",
    "x86_64": "x86_64-linux-android",
}
LIB = "libxime_vault.so"
FLAGS = "-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"


def require(valid, message):
    if not valid:
        raise SystemExit(message)


def git(repo, *args):
    # Keep Gradle, Git hooks and CI checkout credentials out of nested Git operations.
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("GIT_")}
    env.update(GIT_TERMINAL_PROMPT="0", GIT_NO_REPLACE_OBJECTS="1", GIT_OPTIONAL_LOCKS="0")
    cmd = ["git", "-c", "safe.directory=" + repo.as_posix(), "-c", "core.fsmonitor=false",
           "-c", "credential.helper=", "-C", str(repo), *args]
    return subprocess.check_output(cmd, env=env, text=True, encoding="utf-8").strip()


def sdk_path(work, offline):
    supplied = os.getenv("XIME_BITWARDEN_SDK_DIR")
    sdk = Path(supplied).resolve() if supplied else work / "sdk-bw"
    if not supplied and not sdk.exists():
        require(not offline, "Offline build needs XIME_BITWARDEN_SDK_DIR or the cached pinned SDK.")
        with tempfile.TemporaryDirectory(dir=work) as tmp:
            checkout = Path(tmp) / "sdk-bw"
            checkout.mkdir()
            git(checkout, "init", "--quiet")
            git(checkout, "remote", "add", "origin", SDK)
            git(checkout, "fetch", "--no-tags", "--depth=1", "origin", REV)
            git(checkout, "checkout", "--quiet", "--detach", REV)
            checkout.rename(sdk)
    require((sdk / ".git").exists(), "Expected a Bitwarden SDK Git checkout.")
    require(Path(git(sdk, "rev-parse", "--show-toplevel")).resolve() == sdk, "Wrong SDK root.")
    require(git(sdk, "remote", "get-url", "origin") in (SDK, SDK[:-4]), "Unexpected SDK origin.")
    require(git(sdk, "rev-parse", "--verify", "HEAD") == REV, "Wrong Bitwarden SDK revision.")
    require(not git(sdk, "status", "--porcelain", "--ignored", "--untracked-files=normal"),
            "Use a clean SDK checkout, including untracked and ignored files.")
    require(not any(line[0].islower() or line.startswith("S ") for line in git(sdk, "ls-files", "-v").splitlines()),
            "SDK contains assume-unchanged or skip-worktree entries.")
    return sdk


def stage(src, work, sdk):
    bridge = work / "xime-vault"
    bridge.mkdir(exist_ok=True)
    manifest = (src / "Cargo.toml").read_text("utf-8")
    require("../sdk-bw/crates/" in manifest and "bitwarden_license/" not in manifest, "Unexpected SDK paths.")
    prefix = json.dumps(sdk.as_posix(), ensure_ascii=False)[1:-1]
    manifest = manifest.replace("../sdk-bw/crates/", prefix + "/crates/")
    files = {"Cargo.toml": manifest.encode(), "Cargo.lock": (src / "Cargo.lock").read_bytes()}
    for name in ("lib.rs", "v2.rs", "v2_test.rs"):
        files[name] = (src / name).read_bytes()
    for name, content in files.items():
        dest = bridge / name
        if not dest.exists() or dest.read_bytes() != content:
            dest.write_bytes(content)
    return bridge


def toolchain(ndk, target, work, sdk):
    host = {"win32": "windows-x86_64", "linux": "linux-x86_64", "darwin": "darwin-x86_64"}[sys.platform]
    bin_dir = ndk / "toolchains" / "llvm" / "prebuilt" / host / "bin"
    clang = target.replace("armv7-", "armv7a-") + "28-clang"
    windows = sys.platform == "win32"
    cc = bin_dir / (clang + (".cmd" if windows else ""))
    cxx = bin_dir / (clang + "++" + (".cmd" if windows else ""))
    ar = bin_dir / ("llvm-ar.exe" if windows else "llvm-ar")
    require(all(p.is_file() for p in (cc, cxx, ar)), f"Missing Android toolchain in {bin_dir}")
    key = target.replace("-", "_")
    env = os.environ.copy()
    for flag in ("RUSTFLAGS", "CARGO_ENCODED_RUSTFLAGS"):
        env.pop(flag, None)
    paths = [(sdk, "/sdk"), (work, "/vault"),
             (Path(env.get("CARGO_HOME", Path.home() / ".cargo")).resolve(), "/cargo")]
    remap = [f"--remap-path-prefix={prefix}={dest}"
             for src, dest in paths for prefix in dict.fromkeys((str(src), src.as_posix()))]
    env.update({
        f"CARGO_TARGET_{key.upper()}_LINKER": str(cc),
        "CARGO_ENCODED_RUSTFLAGS": "\x1f".join([*FLAGS.split(), *remap]),
        f"CC_{key}": str(cc), f"CXX_{key}": str(cxx), f"AR_{key}": str(ar),
    })
    return env


def audit(bridge, sdk, flags, target, env):
    cmd = ["cargo", "metadata", "--format-version=1", "--filter-platform", target, *flags]
    meta = json.loads(subprocess.check_output(cmd, cwd=bridge, env=env))
    report = []
    for crate in meta["packages"]:
        name, license_id = crate["name"], crate["license"]
        path = Path(crate["manifest_path"]).resolve()
        if crate["source"] is None and path.parent != bridge:
            require(path.is_relative_to(sdk / "crates") and "bitwarden_license" not in path.parts
                    and license_id in ("GPL-3.0-only", "GPL-3.0-only OR LicenseRef-Bitwarden-SDK"),
                    f"Unapproved path dependency: {name}")
        elif crate["source"] is not None:
            require(crate["source"] == "registry+https://github.com/rust-lang/crates.io-index"
                    and not name.startswith("bitwarden-"), f"Unapproved dependency source: {name}")
        report.append({"name": name, "version": crate["version"], "license": license_id,
                       "licenseFile": Path(crate["license_file"]).name if crate["license_file"] else None})
    return report


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--source", type=Path)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--ndk", type=Path)
    parser.add_argument("--abi", nargs="+", choices=ABI, default=["arm64-v8a"])
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--verify-sdk", action="store_true")
    args = parser.parse_args()
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=True)
    sdk = sdk_path(work, args.offline)
    if args.verify_sdk:
        print(REV)
        return
    require(args.source and args.out and args.ndk, "Provide --source, --out, --ndk")
    ndk = args.ndk.resolve()
    require(f"Pkg.Revision = {NDK}" in (ndk / "source.properties").read_text("utf-8").splitlines(),
            f"Expected NDK {NDK}")
    bridge = stage(args.source.resolve(), work, sdk)
    flags = ["--locked"] + (["--offline"] if args.offline else [])
    for abi in dict.fromkeys(args.abi):
        target = ABI[abi]
        env = toolchain(ndk, target, work, sdk)
        report = audit(bridge, sdk, flags, target, env)
        (work / f"licenses-{abi}.json").write_text(json.dumps(report, indent=2) + "\n", "utf-8")
        subprocess.run(["cargo", "build", *flags, "--release", "--lib", "--target", target,
                        "--target-dir", str(work / "target")], cwd=bridge, env=env, check=True)
        output = args.out.resolve() / abi / LIB
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(work / "target" / target / "release" / LIB, output)
        print(f"{abi}: {output.name} ({output.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
