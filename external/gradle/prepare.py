"""Prepare the Android host's portable Gradle dependencies for offline exports."""

import argparse
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", required=True, type=Path, help="Dedicated writable Gradle user home")
    parser.add_argument("--gradle", default=shutil.which("gradle"))
    parser.add_argument("--fetch", action="store_true", help="Allow repository access during provisioning")
    args = parser.parse_args()
    if not args.gradle:
        parser.error("Set --gradle to the local Gradle executable")

    editor = Path(__file__).resolve().parents[2] / "package/editor/infernux_android"
    templates = editor / "templates/host"
    contract = runpy.run_path(str(editor / "host_toolchain.py"))
    parameters = contract["gradle_parameters"]("arm64-v8a", "com.infernux.offlinekit")
    cache = args.cache.resolve()
    env = dict(os.environ, GRADLE_USER_HOME=str(cache))
    # Collect all selected modules into this cache, including host-specific AAPT2.
    env.pop("GRADLE_RO_DEP_CACHE", None)
    with tempfile.TemporaryDirectory(prefix="infernux-android-kit-") as folder:
        project = Path(folder)
        manifest = project / "app/src/main/AndroidManifest.xml"
        manifest.parent.mkdir(parents=True)
        manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
                            '<application android:label="@string/app_name"/></manifest>', encoding="utf-8")
        resources = project / "app/src/main/res/values/strings.xml"
        resources.parent.mkdir(parents=True)
        resources.write_text('<resources><string name="app_name">Infernux</string></resources>', encoding="utf-8")
        java = project / "app/src/main/java/com/infernux/offlinekit/Player.java"
        java.parent.mkdir(parents=True)
        java.write_text("package com.infernux.offlinekit; public class Player extends android.app.Activity {}",
                        encoding="utf-8")
        for name in ("settings.gradle", "gradle.properties", "build.gradle.in", "app/build.gradle.in"):
            source = (templates / name).read_text(encoding="utf-8")
            for key, value in parameters.items():
                source = source.replace(key, value)
            (project / name.removesuffix(".in")).write_text(source, encoding="utf-8")
        command = [args.gradle, "--no-daemon", "--console=plain", "-p", str(project)]
        if not args.fetch:
            command.append("--offline")
        subprocess.run([*command, ":app:assembleDebug", ":app:assembleRelease", ":app:bundleRelease"],
                       env=env, check=True)


if __name__ == "__main__":
    main()
