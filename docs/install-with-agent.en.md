# Installing Huanger with an AI agent on your computer

[简体中文](install-with-agent.md) | English

This document is written for **an AI agent on your computer that can run commands**. With the phone connected over USB, the agent follows the steps below and uses adb to install and set up Huanger. People can follow it too: every command can be copied as is.

This guide starts with the phone APK. If the phone is already set up and you only need computer access, use the [CLI / Skill installation guide](computer-install.en.md) or [MCP guide](mcp.en.md) for your chosen entry point; do not repeat phone installation and permission setup. Step 10 below is also only for users who request computer access.

If you are the user: connect the phone to the computer with a USB cable, turn on USB debugging on the phone (in Developer options, don't change switches this document doesn't mention: some can erase the phone), and send this to the AI agent on your computer:

```
Follow docs/install-with-agent.en.md in the delivered source to install Huanger on the Android phone connected over USB.
```

If you are the AI agent: read the "Rules" first. Start at step 1 when phone installation and setup are needed; for computer access only, use the entry points above.

## Rules

1. **Only install and set up Huanger.** Do what this document describes and nothing else.
2. **Leave unrelated system settings alone.** Do not change the lock screen, screen timeout, display, sound, network, other developer options, or any setting this document does not mention.
3. **Never uninstall a phone app or clear its data**, including Huanger itself. If uninstalling is needed, explain why and let the user decide and do it.
4. **Never handle the user's model API key.** Do not ask for it, type it, or send it over adb. The user enters it in Huanger.
5. **Stop and tell the user whenever a step needs a tap on the phone.** Say what will appear on screen and which button to tap, and wait until the user says it's done.
6. **Before each step, briefly tell the user what you are doing and why, in the user's language.** When a command fails, show the user the exact error, then the likely causes.
7. The commands below are written for a Unix-style shell (macOS, Linux, or WSL / Git Bash on Windows). In Windows PowerShell, rewrite them to do the same thing.

The package name is `xianhuang.mobile` (versions before 0.5.0: `ai.xianhuang.agent`).

## Step 1: Check the prerequisites

### 1.1 adb

```
adb version
```

Success: it prints `Android Debug Bridge version ...`.

If adb is missing, tell the user to download "SDK Platform-Tools" from the Android developer site (there are builds for Windows, macOS and Linux), unzip it and add the folder to PATH, or install platform-tools with their system's package manager. Check again afterwards.

### 1.2 The phone is connected and authorized

```
adb devices
```

Success: **exactly one** device is listed, with state `device`.

- State is `unauthorized`: ask the user to look at the phone and tap "Allow" on the "Allow USB debugging?" prompt (ticking "Always allow from this computer" is fine), then run `adb devices` again.
- The list is empty: ask the user to check that the cable carries data (some cables only charge), that Developer options and USB debugging are on, and to set the USB mode to "File transfer", then try again. Steps 1 and 2 of the [phone control setup guide](setup-guide.en.md) show how to turn on USB debugging.
- More than one device: ask the user to unplug the others or tell you which one to use, then write every command as `adb -s <serial> ...`.

### 1.3 Android version

```
adb shell getprop ro.build.version.sdk
```

- Below 29 (older than Android 10): Huanger cannot be installed. Tell the user the system is too old and stop.
- 29 (Android 10): installation, chat, web and files work; helper/display frames do not provide safe secondary-screen automation, which remains blocked.
- 30 (Android 11): safe automation can use an externally activated local TCP port and this app’s own RSA key. Built-in wireless pairing is not available. Connect only locally; do not start the helper directly over USB.
- 31 to 33 (Android 12/13): built-in wireless pairing or explicit local TCP. Background work on Android 11–13 may affect main-screen input focus; 34+ (Android 14+) is preferred. See the [setup guide](setup-guide.en.md#two-connection-paths) for setup and risks.

### 1.4 CPU architecture

```
adb shell getprop ro.product.cpu.abi
```

- `arm64-v8a`: the Linux sandbox works.
- Anything else: Huanger installs and works normally, just without the Linux sandbox (Settings shows "not supported on this device"). Let the user know and carry on.

## Step 2: Obtain and verify the APK

Use an approved APK from the [official release manifest](https://xianhuang.fun/huanger) or a supplied release artifact. The company gateway provides the release manifest:

```sh
# HUANGER_API 是所连后端的根地址
curl -fsSL "$HUANGER_API/v1/huanger/app/latest" -o release.json
python3 - <<'CHECK'
import json
from pathlib import Path
release = json.loads(Path('release.json').read_text())
print(release['tag_name'])
for asset in release.get('assets', []):
    print(asset['name'], asset.get('size'), asset.get('digest'))
CHECK
```

Choose a complete APK for the device: `-arm64.apk` for arm64-v8a, otherwise universal. Read the attachment's `browser_download_url` rather than constructing a URL. Check its size, SHA-256, package `xianhuang.mobile` and signature; save it as `Huanger.apk` for the following steps. Do not print temporary signed redirect URLs.

If the manifest or a verifiable artifact is unavailable, request an approved APK rather than falling back to a personal project's release.

## Step 3: Install

```
adb install -r Huanger.apk
```

Success: the last line is `Success`.

- Some phones show a confirmation on the phone for installs over USB. Ask the user to watch the phone and tap "Allow" or "Install" when it appears. The command waits until they do.
- On failure, show the user the exact error. Common ones:
  - `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: a copy of Huanger signed with a different key (for example a self-built one) is already installed. The only way to install this one is to uninstall the old one first, and **its chats and settings will be lost**. Explain this and ask whether the user wants to uninstall it themselves. Do not uninstall it for them. Once they have, run the install again.
  - `INSTALL_FAILED_VERSION_DOWNGRADE`: the Huanger on the phone is newer than this APK. No install needed; go to step 4.
  - `INSTALL_FAILED_USER_RESTRICTED` or `INSTALL_FAILED_ABORTED`: the user declined on the phone, or the system blocks installs over USB. Ask the user to look in Developer options for a switch like "Install via USB" and turn it on (only some phones have it), then retry.
  - `INSTALL_FAILED_INSUFFICIENT_STORAGE`: the phone is out of space; ask the user to free some up.

## Step 4: Notification permission (Android 13 and later)

Huanger uses notifications to show task progress and to ask the user to take over. Skip this step if the SDK level is below 33.

```
adb shell pm grant xianhuang.mobile android.permission.POST_NOTIFICATIONS
```

Success: no output.

## Step 5: Turn on Huanger's accessibility service

Only do this for phone app control on Android 11+: Android 11 uses externally activated local TCP; Android 12+ also offers wireless pairing. Skip it on Android 10 or for chat, web and files only; accessibility being off is not an installation failure in those cases.

Huanger uses its accessibility service to read the screen and tap. Turn it on by writing the system setting over adb. The reason: for apps installed from outside an app store, Android often blocks turning accessibility on by hand ("Restricted setting"); writing the setting over adb does not hit that block.

Huanger's accessibility service component (from `HuangerAccessibilityService` in `app/src/main/AndroidManifest.xml`):

```
xianhuang.mobile/ai.xianhuang.agent.a11y.HuangerAccessibilityService
```

This is the same component as the long form `xianhuang.mobile/ai.xianhuang.agent.a11y.HuangerAccessibilityService`; accept either form when checking whether Huanger is already in the list.

**Do not remove other accessibility services the user already has on.** Read the current list, append Huanger only if it is missing (entries are separated by colons), and write it back:

```
ME=xianhuang.mobile/ai.xianhuang.agent.a11y.HuangerAccessibilityService
CUR=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
echo "current: $CUR"
case ":$CUR:" in
  *":$ME:"*|*":xianhuang.mobile/ai.xianhuang.agent.a11y.HuangerAccessibilityService:"*)
    NEW="$CUR" ;;
  *)
    if [ -z "$CUR" ] || [ "$CUR" = "null" ]; then NEW="$ME"; else NEW="$CUR:$ME"; fi ;;
esac
adb shell settings put secure enabled_accessibility_services "'$NEW'"
adb shell settings put secure accessibility_enabled 1
adb shell settings get secure enabled_accessibility_services
```

Success: the last output contains Huanger's component, and every service that was there before is still there.

Notes: `settings get` prints `null` for a setting that was never written; treat it as an empty list. The value is wrapped in single quotes when written back because some service names contain a `$`.

## Step 6: Battery allowlist

Add Huanger to the system's battery-optimization allowlist so background and scheduled tasks are not cut off:

```
adb shell cmd deviceidle whitelist +xianhuang.mobile
```

Success: it prints `Added: xianhuang.mobile` (also when it was already there).
If the phone does not accept `cmd`, use `adb shell dumpsys deviceidle whitelist +xianhuang.mobile` instead; it does the same.

Check:

```
adb shell cmd deviceidle whitelist | grep xianhuang.mobile
```

## Step 7: Start Huanger's phone helper

First, open Huanger once (needed for all uses, to initialize the app and connection scripts):

```
adb shell am start -n xianhuang.mobile/ai.xianhuang.agent.ui.MainActivity
```

`adb shell monkey -p xianhuang.mobile 1` also works. On first launch Huanger walks the user through adding a model; they can skip that for now ("Not now" or similar) and do it in step 8.

On Android 10/11 or for chat, web and files only, go to step 8 after opening the app. The helper is only needed for phone app control; "Phone control" does not need to be ready in those cases.

For phone app control, Huanger's built-in helper starts using Android debugging. Keep the user's chosen method; if they have not chosen, explain the two options:

- **A. Pair wireless debugging (recommended, set up once)**: pair on the phone. With the required permissions retained and wireless debugging and network conditions met, it can recover after a reboot without a computer.
- **B. Start over USB**: run once with the cable connected, without pairing. Run it again after each phone reboot unless A can already recover automatically.

You can use B first, then configure A for recovery. This pairing starts Huanger's phone helper; it does not pair the computer for wireless ADB or enable computer access. Computer access is covered in step 10.

### A. Pair wireless debugging

1. Turn on wireless debugging:

   ```
   adb shell settings put global adb_wifi_enabled 1
   adb shell settings get global adb_wifi_enabled
   ```

   Success: the second command prints `1`. The phone must be on Wi-Fi (internet access not required). If the phone asks "Allow wireless debugging on this network?", ask the user to tap "Allow" and tick "Always allow on this network". If it reads back `0`, the phone is probably not on Wi-Fi, or the user did not allow it in that prompt.

2. Tell the user: in Huanger, open Settings › Phone control to reach the "Set up phone control" (设置手机操作) wizard. (It also opens on first launch after the model setup. If it does not show up, tap the notice in the status card at the top of Settings, or tap Settings › Phone control › Pair again.) The wizard checks Developer options, USB debugging and Wireless debugging by itself and ticks the steps that are already done.

3. The user has to pair on the phone themselves: in the system's "Wireless debugging" page, tap "Pair device with pairing code", and enter the 6-digit code in Huanger's notification (or let Huanger read it). You cannot pair for them. Wait until the user says pairing is done.

4. For where to tap at each step and what to do when stuck, point the user to the [phone control setup guide](setup-guide.en.md).

### B. Start over USB

Huanger must have been opened at least once, so it can write its start script to the phone. With the cable plugged in, run:

```
adb shell sh /sdcard/Android/data/xianhuang.mobile/files/usb-start.sh
```

- If it says the file does not exist: open Huanger with the command above, wait a few seconds and try again. If it is still missing, the Huanger version on the phone may not have this feature yet; use A instead.
- After unplugging, check the helper status on the phone. If phone control becomes unavailable, reconnect and run this command again, or recover through an already-paired option A.
- After a phone reboot, run this command again from the computer unless option A successfully restores the helper.

### Check that it is running

Ask the user to open Huanger's Settings and look at the status card at the top: "Phone control" shows ready (with a model set up too, it says "Model set up · Phone control ready"). If it says "Phone control isn't ready", redo the steps above or see "Troubleshooting" below.

## Step 8: Add a model

Tell the user: in Huanger, open Settings › Model, add a provider, enter their own API key and tap "Test and save"; or, when adding a provider, tap "Continue with ChatGPT" and sign in with a ChatGPT account (Plus or Pro required).

**The user does this step entirely on the phone.** Do not ask for the key, and do not type or send it over adb.

## Step 9: Check the result

```
adb shell dumpsys package xianhuang.mobile | grep versionName
adb shell settings get secure enabled_accessibility_services
```

Success: the first shows the currently installed version. If step 5 was performed, the second should contain Huanger's component; it is not required when phone control setup was skipped.

If task execution needs to be verified, suggest a simple task for the user to send in Huanger themselves. With phone control configured, they can try:

```
Open Settings and tell me the Android version
```

For chat, web and files only, start with an ordinary question. If no task was run, report "Installation and setup checked; task execution unverified."

## Step 10: use from a computer (removed)

From 0.5.4 Xianhuang no longer offers computer access (MCP / CLI / USB start); a computer cannot drive this phone remotely. Skip this step.

## Troubleshooting

| Problem | What to do |
|---|---|
| The phone is not in `adb devices` | Use a cable that carries data; check that USB debugging is on; set the USB mode to "File transfer"; unplug and plug in again. |
| State is `unauthorized` | Ask the user to tap "Allow" on the phone's "Allow USB debugging?" prompt. No prompt: unplug and replug, or tap "Revoke USB debugging authorizations" in Developer options and plug in again. |
| The install is blocked | Ask the user to check the phone for a confirmation prompt, and to turn on a switch like "Install via USB" in Developer options if there is one. For the different-signature error see step 3; uninstalling is the user's call. |
| Accessibility turns itself off again | Redo step 5. Once wireless debugging is paired, Huanger turns it back on by itself (on by default in Settings › Recovery & repair). |
| The phone helper is not running after a restart | With A: connect to Wi-Fi and wait a moment; Huanger recovers by itself. If not, tap Pair again in Settings › Phone control. With only B: run the command from step 7 B again from the computer, or set up A. |
| Download service unavailable | Use a verified delivered APK or obtain one from the [official release manifest](https://xianhuang.fun/huanger), then follow step 2. |
| Wireless debugging won't turn on | The phone must be on Wi-Fi, and the user must allow wireless debugging on this network in the prompt. If it still won't, use B. |
| The MCP client can't reach Huanger over USB (step 10) | Run `adb forward tcp:8765 tcp:8765` again (needed after every replug). After a phone restart, run the step 10 command that turns it on again and update the token. |
| The manual MCP forward fails with `cannot bind`, or the reply isn't from Huanger (step 10) | Port 8765 is taken on the computer. Forward from another free port, e.g. `adb forward tcp:18765 tcp:8765`, and use `http://127.0.0.1:18765/mcp` in the config; nothing changes on the phone. |

## Finally: a short summary for the user

When everything is done, tell the user in their language:

- **What was done**: the current APK version; the chosen computer access method and components actually installed; CLI/Skill version tag and location, or the target MCP client. Report installation, connectivity, Skill/MCP tool discovery and real task execution separately. Report notifications, accessibility, battery settings and the helper according to the required scope, identifying skipped or unverified steps.
- **What the user still needs to do**: configure a model on the phone if needed; complete pairing if phone control and option A were chosen; with B only, restart the helper after a phone reboot. For task verification, have the user send a simple task or test within their existing authorization. If step 10 was performed, link the CLI/Skill [maintenance guide](computer-install.en.md) and explain that ADB access needs `connect` after reboot. For MCP, report whether the client loaded the tools and explain USB forwarding after replugging and token renewal after reboot.
