# Maintaining Huanger

English | [简体中文](CONTRIBUTING.zh-CN.md)

The source branch is `main`. Check the baseline and worktree first. Commit only the intended changes, excluding local signing files, credentials, diagnostics and old APKs.

## Changes and checks

Locate the owning implementation in the [architecture guide](../docs/dev/architecture.md). Run relevant checks and add behavior checks for logic or protocol changes. Verify affected UI and device operations on a test device, and report that separately from automated tests. Review the diff before committing and pushing. APK publication follows [build and release](../docs/dev/build-and-release.md).

```sh
./gradlew :core:test :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

## Commit messages


## Knowledge, models and docs

App and website knowledge lives in `core/src/main/resources/knowledge/`; skills live in `core/src/main/resources/skills/`. See the [format](../docs/dev/knowledge-format.en.md) and [script guide](../docs/dev/skill-scripts.md).

### Model configuration details

Official models come through the account gateway. Custom main models need tool calling; vision and light roles can be configured separately. Verify connections and calls as described in [models and sign-in](../docs/models.en.md). A provider preset or login implementation does not prove external account access.

Run `./gradlew updateReadme` for generated sections. Update the English root README and every translation in `docs/readme/` together. Each translation fingerprints the root README without generated sections (first 12 SHA-256 hex digits), and keeps the same section count and local images. Keep the documentation consistency checks enabled.

## Reports

Use in-app feedback or [support](https://xianhuang.fun/support.html). Include version/build, device, Android version, reproduction and actual results; remove credentials and personal information from attachments.

## Licensing

Product surfaces use company product information. Required attribution stays in NOTICE and its identical APK asset; the standalone relay and third-party components retain their notices. Run license checks after notice changes and provide corresponding sources with runtime distributions.
