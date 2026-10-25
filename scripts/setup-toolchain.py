#!/usr/bin/env python3
"""User-space Android toolchain installer for remindrx-android (no sudo).

Installs pinned, checksum-verified artifacts:
  JDK 17 (Eclipse Temurin)        -> ~/opt/jdk-17
  Android cmdline-tools           -> ~/android-sdk/cmdline-tools/latest
  SDK packages via sdkmanager     -> ~/android-sdk (platform, build-tools, platform-tools)
  Gradle (bootstrap only)         -> ~/opt/gradle-<ver>  (only if this repo has no gradlew;
                                     used once to generate the wrapper)

Usage:
  python3 -I scripts/setup-toolchain.py   # install everything missing

Running sdkmanager accepts the Android SDK license (android-sdk-license).
Idempotent: a component whose target directory exists is skipped.
"""
import hashlib
import os
import shutil
import subprocess
import sys
import tarfile
import urllib.request
import zipfile
from pathlib import Path

HOME = Path.home()
OPT = HOME / "opt"
SDK = HOME / "android-sdk"
DOWNLOADS = HOME / "downloads" / "remindrx-android-toolchain"
REPO = Path(__file__).resolve().parent.parent

JDK_VERSION = "17.0.21+9"
JDK_URL = ("https://github.com/adoptium/temurin17-binaries/releases/download/"
           "jdk-17.0.21%2B9/OpenJDK17U-jdk_x64_linux_hotspot_17.0.21_9.tar.gz")
JDK_SHA256 = "8b9b611d917e3dfd8419d3566b5949226f69b052fed7e109c1368add1dfe8711"

CMDLINE_TOOLS_VERSION = "23.0"
CMDLINE_TOOLS_URL = "https://dl.google.com/android/repository/commandlinetools-linux-16111833_latest.zip"
CMDLINE_TOOLS_SHA1 = "e025545c62a8e64c7559119566a569fb1dec5f60"

SDK_PACKAGES = ["platforms;android-36", "build-tools;36.1.0", "platform-tools"]

GRADLE_VERSION = "9.8.2"
GRADLE_URL = f"https://services.gradle.org/distributions/gradle-{GRADLE_VERSION}-bin.zip"
GRADLE_SHA256 = "21bd5da2de49b642904077f38c0efdc7778e92b3ed0889392dca61b97e389607"

JAVA_HOME = OPT / "jdk-17"


def download(url: str, algo: str, expected: str) -> Path:
    DOWNLOADS.mkdir(parents=True, exist_ok=True)
    dest = DOWNLOADS / url.rsplit("/", 1)[1].replace("%2B", "+")
    if not dest.exists():
        print(f"download {url}", flush=True)
        req = urllib.request.Request(url, headers={"User-Agent": "python-urllib"})
        with urllib.request.urlopen(req) as r, open(dest.with_suffix(".part"), "wb") as f:
            shutil.copyfileobj(r, f)
        dest.with_suffix(".part").rename(dest)
    h = hashlib.new(algo)
    with open(dest, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    if h.hexdigest() != expected:
        dest.unlink()
        sys.exit(f"checksum mismatch for {dest.name}: got {h.hexdigest()}, want {expected}")
    print(f"ok {algo} {dest.name}")
    return dest


def unzip(archive: Path, dest: Path) -> None:
    """Extract keeping unix permission bits (zipfile drops them by default)."""
    with zipfile.ZipFile(archive) as z:
        for info in z.infolist():
            target = (dest / info.filename).resolve()
            if not str(target).startswith(str(dest.resolve())):
                sys.exit(f"unsafe path in {archive.name}: {info.filename}")
            z.extract(info, dest)
            mode = info.external_attr >> 16
            if mode and not info.is_dir():
                os.chmod(target, mode & 0o777)


def install_jdk() -> None:
    if JAVA_HOME.exists():
        print(f"skip JDK ({JAVA_HOME} exists)")
        return
    archive = download(JDK_URL, "sha256", JDK_SHA256)
    staging = OPT / ".jdk-staging"
    staging.mkdir(parents=True, exist_ok=True)
    with tarfile.open(archive) as t:
        t.extractall(staging, filter="tar")
    (top,) = list(staging.iterdir())
    top.rename(JAVA_HOME)
    staging.rmdir()


def install_cmdline_tools() -> None:
    latest = SDK / "cmdline-tools" / "latest"
    if latest.exists():
        print(f"skip cmdline-tools ({latest} exists)")
        return
    archive = download(CMDLINE_TOOLS_URL, "sha1", CMDLINE_TOOLS_SHA1)
    staging = SDK / "cmdline-tools" / ".staging"
    staging.mkdir(parents=True, exist_ok=True)
    unzip(archive, staging)
    (staging / "cmdline-tools").rename(latest)
    staging.rmdir()


def env() -> dict:
    e = dict(os.environ, JAVA_HOME=str(JAVA_HOME), ANDROID_HOME=str(SDK))
    e["PATH"] = f"{JAVA_HOME / 'bin'}:{e.get('PATH', '')}"
    return e


def install_sdk_packages() -> None:
    sdkmanager = SDK / "cmdline-tools" / "latest" / "bin" / "sdkmanager"
    yes = "y\n" * 50
    subprocess.run([str(sdkmanager), "--licenses"], input=yes, text=True, env=env(),
                   check=True, stdout=subprocess.DEVNULL)
    subprocess.run([str(sdkmanager), *SDK_PACKAGES], input=yes, text=True, env=env(), check=True)


def install_gradle() -> Path:
    home = OPT / f"gradle-{GRADLE_VERSION}"
    if not home.exists():
        unzip(download(GRADLE_URL, "sha256", GRADLE_SHA256), OPT)
    return home


def generate_wrapper() -> None:
    gradle = install_gradle() / "bin" / "gradle"
    subprocess.run([str(gradle), "--no-daemon", "-p", str(REPO), "wrapper",
                    "--gradle-version", GRADLE_VERSION, "--distribution-type", "bin",
                    "--gradle-distribution-sha256-sum", GRADLE_SHA256],
                   env=env(), check=True)


def report() -> None:
    subprocess.run([str(JAVA_HOME / "bin" / "java"), "-version"], check=True)
    sdkmanager = SDK / "cmdline-tools" / "latest" / "bin" / "sdkmanager"
    subprocess.run([str(sdkmanager), "--version"], env=env(), check=True)
    subprocess.run([str(sdkmanager), "--list_installed"], env=env(), check=True)


if __name__ == "__main__":
    install_jdk()
    install_cmdline_tools()
    install_sdk_packages()
    if not (REPO / "gradlew").exists():
        generate_wrapper()
    report()
