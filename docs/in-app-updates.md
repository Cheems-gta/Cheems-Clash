# Doreena in-app update preview

This branch adds a manual update check, download, progress and system-confirmed installation. It uses the existing Android application ID and does not change profiles or VPN permission. No scheduled checks or automatic installs.

Official release channel contract (not published yet):
- GitHub release tag: `doreena-stable`, not a preview or prerelease.
- Assets: `update.json` and `Doreena.apk`.
- JSON fields: channel="stable", packageName="com.cheems.clash", versionCode (strictly increasing integer), versionName, sizeBytes, sha256 (64 hex chars), optional notes.
- Publish only after native/Android build, on-device upgrade and signature continuity checks. The APK must retain the installed signing certificate; Android also enforces its package signature. Do not ship or regenerate a debug key and expect existing installations to upgrade.
- Do not point the stable tag at unverified preview APKs. If the release does not exist, the UI reports that no official update manifest has been published.

Tests required before release: absent manifest, old version, malformed/oversize manifest, interrupted/oversize download, wrong checksum, wrong package/version/signature, explicit system installer consent, configuration retention and repeat update. The first update-capable APK needs a manual installation with matching signature. No actual stable release is created by this branch.
