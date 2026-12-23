# Releases

SceleSync uses semantic versions beginning with `v1.0.0`. A successful push to `main` automatically creates a signed GitHub release. Pull requests run verification without publication.

| Change in the commits since the last release | Next version (from `1.0.0`) |
| --- | --- |
| `feat:` | `1.1.0` |
| `fix:`, `refactor:`, `perf:`, `docs:`, `ci:`, or other maintenance | `1.0.1` |
| `!` in a Conventional Commit header or a `BREAKING CHANGE:` footer | `2.0.0` |

The highest applicable increment wins when a push contains several commits. If a build fails, the next successful release covers all commits since the last published semantic tag. A rerun of an already published commit does not create a new version. Main-branch runs are queued so releases do not race one another.

## Release notes

Use descriptive Conventional Commit subjects. The workflow includes every commit since the previous version, grouped by features, fixes, UX, performance, refactoring, documentation, tests and maintenance. Commit bodies are included when present.

For larger changes, add a short Markdown file under `docs/changes/` with a unique filename. Explain what changed and include migration details if users need them. New or updated notes appear in the next release. `initial-release.md` describes the first semantic release.

## APK updates

- The Android `versionName` matches the release tag without the `v` prefix.
- The `versionCode` is 1000 plus the number of commits reachable from the release commit. This is higher than the legacy build series and grows for successive releases on main.
- Existing release signing credentials and the application ID are retained to support in-place updates.
- Every release includes `SceleSync.apk`, `SceleSync.apk.sha256`, a source commit link, and a full change-history link.

To verify a downloaded APK on Linux, place both assets in the same directory and run `sha256sum -c SceleSync.apk.sha256`.

## Verification and signing

The workflow runs release planning tests, Android unit tests, and lint before assembling the APK. The publishing job signs and verifies the APK using the existing repository secrets `SCELESYNC_ANDROID_KEYSTORE_BASE64` and `SCELESYNC_ANDROID_KEYSTORE_PASSWORD`. Keep the same signing key for future releases.

Unsigned CI artifacts expire after seven days. Published releases remain available through GitHub Releases.
