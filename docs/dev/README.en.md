# Huanger engineering guide

Source baseline: 0.3.8 (63), package `xianhuang.mobile` (code namespace `ai.xianhuang.agent`), main branch `main`. [简体中文](README.md)

## Start here

Read [build and release](build-and-release.md), [architecture](architecture.md), [verification limits](roadmap.md), the [development rules](development.md) (commit messages match the backend repository) and [architecture decisions](../decisions/README.md). The detailed engineering documents are primarily in Chinese.

## Topics

- [Knowledge format](knowledge-format.en.md) and [skill scripts](skill-scripts.md).
- [Safety center and one-tap stop](safety-center.md) (Chinese): the real limit and test behind each safety-center row, in-task safety moments and the end-of-task summary, the accessibility first-run guide, one-tap stop.
- [Persona and read aloud](persona-and-read-aloud.md): per-chat speaking style (tone and form of address only); one-tap and automatic read-aloud with the system TTS.
- [Password vault](vault.md): on-device encrypted payment passwords entered on the background screen after each authorization; design, threat model and limits.
- [Local PII detection](pii.md) (Chinese): unified regex + checksum detection of phone numbers, IDs, cards, keys and one-time codes; callers and the relation to the server-side reject rules.
- [Secondary screen boost](page-rules.md) (Chinese): page rules that close update prompts, red-packet and notification-guide popups on the secondary screen — format, delivery, client-side deny list, throttling, hit log.
- Rule authoring standard and route replay standard (Chinese): the evidence a rule must carry (snapshots, counter-example snapshots, version range, per-brand checks), the check tool and offline snapshot regression, and when route replay is released, downgraded or not recorded.
- [Screen trace](screen-trace.md) (Chinese): privacy-scrubbed UI skeletons and action edges kept on the device for building app page graphs offline — what is stored, scrubbing rules, excluded packages and pages, caps, wiring (off by default, never uploaded).
- Side-screen speedup A/B/C eval: tier switches, unified step cap and the comparison script.
- [Decision model](decision-model.md) (Chinese): a layer that only picks among given options and returns probabilities (System One) — backend contract, off/shadow/on modes, thresholds, injection point, privacy.
- [App access](app-access.md), [model account sign-in](account-signin.md) and [sign-in checks](chatgpt-signin-check.md).
- [Remote CLI / MCP](remote-mcp.md) and [device access verification](remote-device-access-check.md).
- [Connected-apps catalog format](connectors-schema.md) (schema 3) and [adding a connected app](connectors-playbook.md).
- Device evaluation and [runtime rebuilding / corresponding sources](../../tools/sandbox/README.md).

## Account and data flow

`HuangerAccount.kt` handles the account and official models; `CloudSync.kt` synchronizes memory and accepted personal skills. It does not upload conversation history and requests cleanup of old remote conversations. Model requests still transmit the content required for inference. See [data handling](../disclaimer.en.md).
