#!/usr/bin/env python3
"""Generate a stable update manifest from an independently verified signed APK."""
import hashlib
import json
import pathlib
import re
import subprocess
import sys

def output(*args):
    return subprocess.check_output(args, text=True)

def manifest(tools, apk, expected):
    if not re.fullmatch(r"[0-9a-fA-F]{64}", expected):
        raise ValueError("Invalid expected signing certificate SHA-256")
    tools, apk = pathlib.Path(tools), pathlib.Path(apk)
    verified = output(str(tools / "apksigner"), "verify", "--verbose", "--print-certs", str(apk))
    certs = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})", verified)
    if len(certs) != 1 or certs[0].lower() != expected.lower():
        raise ValueError("APK signer differs from configured release certificate")
    badging = output(str(tools / "aapt"), "dump", "badging", str(apk))
    match = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    if not match or match[1] != "com.cheems.clash" or not 0 < int(match[2]) <= 2147483647:
        raise ValueError("Unexpected package or version")
    if "application-debuggable" in badging:
        raise ValueError("Debuggable APK must not enter stable channel")
    size = apk.stat().st_size
    if not 0 < size <= 200 * 1024 * 1024:
        raise ValueError("APK outside supported size")
    with apk.open("rb") as f:
        digest = hashlib.file_digest(f, "sha256").hexdigest()
    return {"channel": "stable", "packageName": match[1], "versionCode": int(match[2]),
            "versionName": match[3], "sizeBytes": size, "sha256": digest,
            "signerSha256": certs[0].lower(), "notes": "Verified Android release. Confirm installation in the system installer."}

def compare(old, new):
    if old.get("channel") != "stable" or new.get("channel") != "stable":
        raise ValueError("Unexpected update channel")
    if old.get("packageName") != new.get("packageName"):
        raise ValueError("Package changed")
    if not old.get("signerSha256") or old["signerSha256"] != new["signerSha256"]:
        raise ValueError("Release signer changed")
    if int(new["versionCode"]) <= int(old["versionCode"]):
        raise ValueError("Stable version must increase")

if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "--compare":
        compare(json.loads(pathlib.Path(sys.argv[2]).read_text()), json.loads(pathlib.Path(sys.argv[3]).read_text()))
    elif len(sys.argv) == 5:
        pathlib.Path(sys.argv[4]).write_text(json.dumps(manifest(*sys.argv[1:4]), ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    else:
        raise SystemExit("usage: doreena_release.py TOOLS APK SIGNER_SHA256 OUT or --compare OLD NEW")
