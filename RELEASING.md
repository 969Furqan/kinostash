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
