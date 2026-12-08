# Releasing a new version

1. Put the new version in `VERSION` (for example `0.3.1`). Versions must always increase.
2. Add a `## 0.3.1` section at the top of `CHANGELOG.md`; it becomes the release notes the app shows.
3. Commit and push to `main`.

The **Release** workflow notices that `v0.3.1` hasn't been released yet, builds signed APKs (one per CPU type
plus universal), writes `SHA256SUMS.txt`, and publishes the GitHub Release (creating the `v0.3.1` tag).
Installed apps see it under Settings → App updates and in their daily check.

The version code is derived from the version (`1.2.3` → 10203). Signing uses the repository secrets
`KINOSTASH_KEYSTORE_BASE64`, `KINOSTASH_KEYSTORE_PASSWORD`, `KINOSTASH_KEY_ALIAS` and `KINOSTASH_KEY_PASSWORD`;
the app refuses updates signed with any other key.

## Windows installer signing (SignPath)

The Windows installer is signed through [SignPath Foundation](https://signpath.org) (see
[CODE_SIGNING.md](CODE_SIGNING.md)). Until the `SIGNPATH_API_TOKEN` secret exists, the Release workflow
publishes it unsigned. One-time setup after SignPath approves the project:

1. On signpath.io, in the Kinostash project:
   - link the predefined trusted build system **GitHub.com** and install the SignPath GitHub App on this repository;
   - paste [`.signpath/artifact-configuration.xml`](.signpath/artifact-configuration.xml) as the default artifact configuration;
   - note the organization id, project slug and signing policy slug (usually `release-signing`).
2. Create an API token for a user with submitter rights on that signing policy.
3. In this repository's settings (Secrets and variables → Actions) add:
   - secret `SIGNPATH_API_TOKEN`
   - variable `SIGNPATH_ORGANIZATION_ID`
   - variables `SIGNPATH_PROJECT_SLUG` and `SIGNPATH_SIGNING_POLICY_SLUG` if they aren't `kinostash` and `release-signing`.

From then on every release waits at "Sign the installer" until you approve the signing request on
signpath.io (it waits up to 2 hours; re-run the job if you miss it). The workflow checks the signature
before publishing.

## Update safety (checked before 1.0)

- **Android signing key.** Every release from v0.3.0 to v0.21.91 is signed with the same certificate:
  `SHA-256 e42877499a89e11574695cf7232a7a50d83d0089279f592de41f7a910e553126`.
  Android installs an update only if it's signed with this key, so the keystore behind the
  `KINOSTASH_KEYSTORE_BASE64` secret must never be lost or replaced. Keep an offline copy of the
  `.jks` file and its passwords somewhere safe (a password manager and a USB stick).
  Check a release with: `apksigner verify --print-certs kinostash-X.Y.Z-universal.apk`.
- **Version numbers only go up** (`shared/.../update/VersionCodes.kt`, checked by `VersionCodesTest`):
  - Android `versionCode` = major·1,000,000 + minor·1,000 + patch. Until 0.21.91 it was ·10,000/·100,
    which would have collided at patch 100 (0.21.100 = 0.22.0 = 2200).
  - Windows MSI version = (major+1).minor.patch, because 0.x releases were installed as 1.x.y;
    1.0.0 therefore installs as 2.0.0 and upgrades cleanly.
