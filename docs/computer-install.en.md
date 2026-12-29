# Computer CLI / Skill

> **Removed (from 0.5.4)**: to prevent device farms and bulk automation, Xianhuang no longer offers computer access (MCP / CLI / USB start). This page is kept for reference only.

[简体中文](computer-install.md) | English

## Before installing

Use Python 3.10+ and ADB for USB access. Install an approved phone APK and sign in to 闲晃; complete [phone setup](setup-guide.en.md) when app control is needed. Computer tools and the phone APK are installed and updated separately.

Install from an authorized company checkout or delivered source archive matching the phone version. See [source access](dev/build-and-release.md). The product website is not a Git or source-archive endpoint.

## CLI: install, update and remove

From the source root:

```sh
python3 -m venv .venv-cli
.venv-cli/bin/python -m pip install ./tools/huanger
.venv-cli/bin/huanger --version
```

On Windows use `.venv-cli\Scripts\python.exe` and `.venv-cli\Scripts\huanger.exe`. Below, `huanger` means the installed command; activate the environment or use its full path.

For an update or rollback, obtain the target source revision and run `-m pip install --force-reinstall ./tools/huanger` with the same interpreter. Remove it with `-m pip uninstall huanger-phone-cli`; phone data is unaffected.

## Skill: install, update and remove

Copy the complete source `tools/huanger/` folder to the agent's supported skills directory as `huanger`, including SKILL.md, scripts and LICENSE. Include the root NOTICE when distributing the standalone source.

```sh
python3 <skills-directory>/huanger/scripts/huanger_cli.py --version
```

Use `py -3` on Windows. Move the old directory aside before replacing it; remove only that skill directory when uninstalling. Start a new agent session. The Skill prefers an installed `huanger` command; updating the Skill does not update that CLI.

## After installing: check the connection

With only the Skill installed, replace `huanger` below with `python3 <skills-directory>/huanger/scripts/huanger_cli.py` (`py -3` on Windows).

Over USB or connected wireless ADB:

```bash
huanger devices --json
huanger connect --device SERIAL --json
huanger doctor --device SERIAL --json
```

Directly over Wi-Fi / a private network (first turn on network access in Settings › Connect a computer on the phone):

```bash
huanger --url http://PHONE:8765 --token-file /path/to/private-token-file doctor --json
```

**A successful `connect` or `doctor` does not mean a task gets done.** They only show that the API is reachable and device state is readable; `doctor` reports the model configuration as unverified, and neither shows that the agent has loaded the Skill. To verify a real task, submit a simple one with `huanger task run`, then use `huanger task wait` until it reports `done` and check the result; see [Task commands](cli.en.md#tasks).

| Symptom | What to do |
| --- | --- |
| `incompatible_api` | The APK on the phone is too old to include task API v1; update it. |
| `stale_connection` | The phone has rebooted; run `connect` again. |
| `device_selection` | More than one phone is online; find the serial with `huanger devices` and add `--device SERIAL`. |
| `connection_info` | Huanger's connection information could not be read (the phone is locked, Huanger hasn't been opened yet, and so on): unlock the phone, open Huanger once, then run `connect` again. |
| `adb` / `adb_unavailable` | Make sure adb is on PATH and the phone shows as `device` in `adb devices`, open Huanger once on the phone, then run `connect` again. |
| The agent does not see the Skill | Check for an extra nested folder and that `scripts/` was copied too, then start a new session. |

Removing the computer tools does not delete phone data or turn off computer access on the phone. To stop remote access, turn off the relevant switch in Settings › Connect a computer on the phone.
