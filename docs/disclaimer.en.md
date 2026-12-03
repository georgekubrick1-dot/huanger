# Data, operating limits and licensing

Applies to source baseline 0.3.8. [简体中文](disclaimer.md)

## Data handling

| Use | Current implementation |
| --- | --- |
| Account, quota and feedback | Company gateway, scoped to the account |
| Official models | Requests pass through the company gateway to its configured model service; required text, page information or screenshots can be included |
| Custom models | Requests go to the configured provider; changing the model source does not disable account synchronization |
| Conversation history and attachments | Kept on the phone by the current client, not uploaded for history sync; login requests deletion of older remote conversations and attachments |
| Memory and accepted personal skills | Synchronized after sign-in; remote memory restores an empty local store and missing skills are retrieved |
| Password vault | Encrypted on this phone only (in a non-backed-up folder); never uploaded, synced, exported or written to run records; the model only sees entry names, never passwords. See [features](features.en.md#password-vault) |
| Updates | The company gateway supplies the release manifest and download addresses |
| Browser and sandbox | The browser visits task websites; sandbox networking is disabled by default |


## Operating limits

Verify results against actual pages, files or business receipts. Background control depends on the device, OS, permissions and target app. Authentication, payment and sensitive pages may require manual takeover; see [modes](modes.en.md). Remove credentials and personal data before submitting diagnostics or screenshots. An implemented integration does not guarantee current third-party service access.

## Licensing

See [Apache License 2.0](../LICENSE), [NOTICE](../NOTICE) and [third-party notices](../licenses/THIRD_PARTY_NOTICES.md). License texts and NOTICE are also bundled as app resources. PRoot, talloc and the Alpine runtime retain their own licenses. Follow the [sandbox guide](../tools/sandbox/README.md) to rebuild and provide corresponding source archives with APK distributions.
