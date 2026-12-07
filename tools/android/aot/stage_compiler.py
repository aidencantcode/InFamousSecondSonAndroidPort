#!/usr/bin/env python3
"""Stage the native ARM64 AOT recompiler into out/bionic/aot from the public Shadow of the
Colossus Daedalus AOT release (erickmendes22/ShadowOfTheColossus-Android-Aot, GPL): the
bb-recomp binary (ducvd89/Bloodborne-android-rebuild-tool, GPL-3.0-or-later), its aarch64
helper bundle and licenses. The compiler must match the hash pinned in profile.json, because
compiled game libraries are cached on the device under that profile. No game content is used:
the game is compiled on the device from the player's own files.

usage: stage_compiler.py <Shadow-of-the-Colossus-Daedalus-AOT-*.apk> [out/bionic/aot]"""
import json
import shutil
import sys
import tarfile
import zipfile
from hashlib import sha256
from pathlib import Path, PurePosixPath

ROOT = Path(__file__).resolve().parents[3]


def main():
    apk = Path(sys.argv[1])
    out = Path(sys.argv[2]) if len(sys.argv) > 2 else ROOT / "out/bionic/aot"
    profile = ROOT / "tools/android/aot/profile.json"
    expected = json.loads(profile.read_text())["compiler"]
    if out.exists():
        shutil.rmtree(out)
    (out / "bin").mkdir(parents=True)
    with zipfile.ZipFile(apk) as z:
        tool = z.read("lib/arm64-v8a/libbbrecomp.so")
        if sha256(tool).hexdigest() != expected:
            raise SystemExit(f"AOT compiler hash {sha256(tool).hexdigest()} != pinned {expected}")
        (out / "bin/bb-recomp").write_bytes(tool)
        (out / "bin/bb-recomp").chmod(0o755)
        with z.open("assets/runtime.payload") as src, tarfile.open(fileobj=src, mode="r|gz") as archive:
            for entry in archive:
                parts = PurePosixPath(entry.name).parts
                if (entry.isfile() and parts[:3] == ("sotcport", "arm64", "aot") and len(parts) > 4
                        and parts[3] in ("licenses", "bundle") and ".." not in parts):
                    target = out.joinpath(*parts[3:])
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with target.open("wb") as dst:
                        shutil.copyfileobj(archive.extractfile(entry), dst)
    if not (out / "bundle/helpers-aarch64.o").is_file():
        raise SystemExit("AOT helper bundle missing from the release payload")
    shutil.copy2(profile, out / "profile.json")
    files = sorted(p.relative_to(out).as_posix() for p in out.rglob("*") if p.is_file())
    print(f"AOT recompiler staged in {out}: {len(files)} files, compiler {expected[:12]}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
