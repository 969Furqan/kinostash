# Code signing policy

Free code signing provided by [SignPath.io](https://signpath.io), certificate by [SignPath Foundation](https://signpath.org).

The Windows installer (`kinostash-<version>-windows-x64.msi`) on the
[releases page](https://github.com/969Furqan/kinostash/releases) is signed. It is built from this
repository's source by the [Release workflow](.github/workflows/release.yml) on GitHub-hosted
runners, and SignPath only signs installers that come from that workflow. Every release is approved
by hand before it is signed.

Only the installer itself is signed. The files inside it that come from other open-source projects
(the Java runtime and launcher, and VLC's libVLC) are included as their projects publish them.

## Team roles

- Committers and reviewers: [Furqan Azhar](https://github.com/969Furqan)
- Approvers: [Furqan Azhar](https://github.com/969Furqan)

Changes from anyone else arrive as pull requests and are reviewed before they are merged.

## Privacy policy

See [PRIVACY.md](PRIVACY.md). In short: this program will not transfer any information to other
networked systems unless specifically requested by the user or the person installing or operating
it. Kinostash has no accounts of its own, no analytics and no telemetry.
