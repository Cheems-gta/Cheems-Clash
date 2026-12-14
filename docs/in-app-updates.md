# Doreena in-app update preview

This branch adds a manual update check, download, progress and system-confirmed installation. It uses the existing Android application ID and does not change profiles or VPN permission. No scheduled checks or automatic installs.

Official release channel contract (not published yet):
- GitHub release tag: `doreena-stable`, not a preview or prerelease.
- Assets: `update.json` and `Doreena.apk`.
- JSON fields: channel="stable", packageName="com.cheems.clash", versionCode (strictly increasing integer), versionName, sizeBytes, sha256 (64 hex chars), optional notes.
- Publish only after native/Android build, on-device upgrade and signature continuity checks. The APK must retain the installed signing certificate; Android also enforces its package signature. Do not ship or regenerate a debug key and expect existing installations to upgrade.
- Do not point the stable tag at unverified preview APKs. If the release does not exist, the UI reports that no official update manifest has been published.

Tests required before release: absent manifest, old version, malformed/oversize manifest, interrupted/oversize download, wrong checksum, wrong package/version/signature, explicit system installer consent, configuration retention and repeat update. The first update-capable APK needs a manual installation with matching signature. No actual stable release is created by this branch.

## Release pipeline

The old 0.3.6 and 0.3.7 preview APKs used different signing certificates. The preview cache cannot guarantee upgrades. Never publish a newly generated debug key as the stable signer.

Configure repository Actions secrets DOREENA_KEYSTORE_B64, DOREENA_KEYSTORE_PASSWORD, DOREENA_KEY_PASSWORD and DOREENA_KEY_ALIAS, and Actions variable DOREENA_SIGNER_SHA256 with the certificate SHA-256 (64 hex characters). Use a privately backed-up signing key; never commit it or expose it in logs, artifacts, or chat. If the previous preview signing key cannot be recovered, a one-time migration to the stable key is needed; back up configuration before any uninstall.

On the Android APK workflow select branch feature/doreena-in-app-update and mode signed_candidate. Install/test the signed artifact on Android. For release, dispatch the same branch/commit with publish_verified, candidate_run_id and device_verified=true after testing. The publisher verifies the exact artifact, package, version, signature, checksum, and strictly increasing version; it uploads the official APK then its manifest, verifies both downloads, and does not publish a debug preview. If assets are briefly inconsistent during replacement the client fails closed on checksum. New stable release requires successful manual verification. Retain private signing key securely across versions.
