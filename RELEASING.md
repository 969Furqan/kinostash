# Releasing a new version

1. Put the new version in `VERSION` **and** in `rust/Cargo.toml` (`[workspace.package] version`), for
   example `0.17.1`. Versions must always increase (the release fails if the two differ).
2. Add a `## 0.17.1` section at the top of `CHANGELOG.md`; it becomes the release notes the app shows.
3. Commit and push to `main`.

The **Release** workflow notices that `v0.17.1` hasn't been released yet and builds the Rust apps
(`rust/`, through `rust-package.yml`): signed APKs (one per CPU type plus universal), the Windows MSI
and the Linux .deb. It collects the sources of the GPL/LGPL libraries in them into
`kinostash-<version>-gpl-sources.tar`, writes `SHA256SUMS.txt`, and publishes the GitHub Release
(creating the tag). Installed apps — Rust ones and the Kotlin ones up to 0.16.2 — see it under
Settings → App updates and in their regular check.

workflow) with **dry run** ticked, on any branch: everything is built and kept as artifacts. Those
builds (and any other test build) are labelled `<VERSION>-test.<run>`, so installing them never
blocks the real release of that version: the apps offer it as an update.
workflow) with **dry run** ticked, on any branch: everything is built and kept as artifacts.

The apps are distributed under the GPL-3.0 (see THIRD_PARTY_NOTICES.md); keep the gpl-sources file on
every release, and if you add a GPL/LGPL library, make sure it ends up in it.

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
