"""Builds a signed Darkloom and publishes it as a GitHub release, where the app's updater finds it.

    python tools/publish.py --dry-run          # do everything except publish
    python tools/publish.py                    # publish the next version, for example 0.1.4 after 0.1.3
    python tools/publish.py --version 0.2.0    # choose the version
    python tools/publish.py --notes "Adds filters to the camera"

Publishes exactly what is on GitHub's main branch. Needs what tools/build.py needs, and the GitHub
command line tool (https://cli.github.com), signed in with `gh auth login`.

The first run makes the release key in ~/.darkloom, outside the repository. BACK THAT FOLDER UP and
keep it private. Android only installs an update signed with the same key as the app it replaces, so
without the key nobody who has Darkloom can ever update it.
"""

import argparse
import hashlib
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
from pathlib import Path

import build

REPOSITORY = "CyberOwl7/Darkloom"
FEED = "update.properties"
FEED_URL = f"https://github.com/{REPOSITORY}/releases/latest/download/{FEED}"
KEYS = Path(os.environ.get("DARKLOOM_KEYS", Path.home() / ".darkloom"))
OUTPUT = build.ROOT / "build/release"


def ask(*command):
    result = subprocess.run(command, cwd=build.ROOT, capture_output=True, text=True, encoding="utf-8")
    if result.returncode:
        sys.exit(f"{' '.join(command)} failed:\n{result.stderr.strip()}")
    return result.stdout.strip()


def number(version):
    """The same sum as in app/build.gradle.kts."""
    match = re.fullmatch(r"(\d+)\.(\d{1,2})\.(\d{1,2})", version)
    if not match:
        sys.exit(f"{version} is not a version. Use three numbers such as 0.2.0, the last two below 100.")
    major, minor, patch = map(int, match.groups())
    return major * 10_000 + minor * 100 + patch


def published():
    """Versions already published, oldest first. Reads tags too, so a half-finished run cannot reuse a number."""
    tags = ask("git", "ls-remote", "--tags", "--refs", "origin").splitlines()
    names = [line.rsplit("/v", 1)[1] for line in tags if re.search(r"refs/tags/v\d+\.\d{1,2}\.\d{1,2}$", line)]
    return sorted(names, key=number)


def choose(wanted):
    done = published()
    if wanted is None:
        if not done:
            return "0.1.0"
        latest = number(done[-1]) + 1
        return f"{latest // 10_000}.{latest // 100 % 100}.{latest % 100}"
    if done and number(wanted) <= number(done[-1]):
        sys.exit(f"{done[-1]} is already published, so {wanted} would never be offered as an update.")
    return wanted


def check_source():
    if ask("git", "status", "--porcelain"):
        sys.exit("There are changes that are not committed. Publish only what is on GitHub's main branch.")
    ask("git", "fetch", "origin", "main")
    if ask("git", "rev-parse", "HEAD") != ask("git", "rev-parse", "FETCH_HEAD"):
        sys.exit("This is not the latest main branch. Run: git switch main, then git pull")


def signing(published_before):
    """Finds the release key, or makes it before the first release."""
    settings = KEYS / "signing.properties"
    if settings.exists():
        return settings
    if published_before:
        sys.exit(f"The release key is missing from {KEYS}. Restore it from your backup. A new key cannot update the app.")
    KEYS.mkdir(mode=0o700, parents=True, exist_ok=True)
    store = KEYS / "release.p12"
    if store.exists():
        sys.exit(f"{store} exists without its signing.properties. Restore that file from your backup.")
    password = secrets.token_urlsafe(32)
    tool = Path(build.jdk()) / "bin" / ("keytool.exe" if os.name == "nt" else "keytool")
    build.run(
        tool, "-genkeypair", "-keystore", store, "-storetype", "PKCS12", "-alias", "darkloom",
        "-keyalg", "RSA", "-keysize", "4096", "-validity", "36500", "-dname", "CN=Darkloom",
        "-storepass:env", "DARKLOOM_PASSWORD", "-keypass:env", "DARKLOOM_PASSWORD",
        env={**os.environ, "DARKLOOM_PASSWORD": password},
    )
    settings.touch(mode=0o600)
    settings.write_text(f"storeFile={store.name}\nkeyAlias=darkloom\npassword={password}\n", encoding="utf-8")
    store.chmod(0o600)
    print(f"\nMade the release key in {KEYS}. Back that folder up now, somewhere private.\n")
    return settings


def describe(apk, version, folder):
    """Writes the file the updater reads. Update.kt parses it."""
    details = json.loads((apk.parent / "output-metadata.json").read_text(encoding="utf-8"))
    built = details["elements"][0]
    if (built["versionName"], built["versionCode"]) != (version, number(version)):
        sys.exit(f"The build says {built['versionName']} ({built['versionCode']}), not {version} ({number(version)}).")
    min_sdk = re.search(r"minSdk = (\d+)", (build.ROOT / "app/build.gradle.kts").read_text(encoding="utf-8"))[1]
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    copy = folder / f"Darkloom-{version}.apk"
    shutil.copyfile(apk, copy)
    data = copy.read_bytes()
    feed = folder / FEED
    feed.write_text(
        f"versionCode={number(version)}\nversionName={version}\nminSdk={min_sdk}\napk={copy.name}\n"
        f"size={len(data)}\nsha256={hashlib.sha256(data).hexdigest()}\n",
        encoding="utf-8",
    )
    return copy, feed


def check_signature(apk):
    tools = sorted((Path(build.sdk()) / "build-tools").iterdir(), key=lambda p: [int(n) for n in re.findall(r"\d+", p.name)])
    jar = tools[-1] / "lib/apksigner.jar"
    java = Path(build.jdk()) / "bin" / ("java.exe" if os.name == "nt" else "java")
    lines = ask(str(java), "-jar", str(jar), "verify", "--print-certs", str(apk))
    if "CN=Darkloom" not in lines:
        sys.exit(f"The app is not signed with the release key:\n{lines}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--version", help="for example 0.2.0")
    parser.add_argument("--notes", default="", help="what is new, shown on the release page")
    parser.add_argument("--dry-run", action="store_true", help="build and check, but publish nothing")
    parser.add_argument("--yes", action="store_true", help="do not ask before publishing")
    options = parser.parse_args()

    if not options.dry_run:
        check_source()
        ask("gh", "auth", "status")
    version = choose(options.version)
    number(version)
    print(f"Building Darkloom {version}")
    key = signing(published())
    build.gradle(
        *build.CHECKS, ":app:assembleRelease",
        version=version, update_url=FEED_URL, env={"DARKLOOM_SIGNING": str(key)},
    )
    apk, feed = describe(build.APK_FOLDER / "release/app-release.apk", version, OUTPUT)
    check_signature(apk)
    print(f"\nBuilt {apk}")
    if options.dry_run:
        print("Dry run: nothing was published.")
        return

    private = ask("gh", "api", f"repos/{REPOSITORY}", "--jq", ".private") == "true"
    if private:
        print(f"{REPOSITORY} is private, so phones cannot reach this update until the repository is made public.")
    if not options.yes and input(f"Publish Darkloom {version} to {REPOSITORY}? Type yes: ").strip().lower() != "yes":
        sys.exit("Nothing was published.")
    # A draft stays hidden until both files are up, so phones never see half a release.
    tag = f"v{version}"
    head = ask("git", "rev-parse", "HEAD")
    ask("gh", "release", "create", tag, str(apk), str(feed), "--repo", REPOSITORY, "--target", head,
        "--title", f"Darkloom {version}", "--notes", options.notes, "--draft")
    ask("gh", "release", "edit", tag, "--repo", REPOSITORY, "--draft=false", "--latest")
    print(f"Published https://github.com/{REPOSITORY}/releases/tag/{tag}")


if __name__ == "__main__":
    main()
