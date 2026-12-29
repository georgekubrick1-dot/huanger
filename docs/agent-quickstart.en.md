# Computer agent quickstart

[简体中文](agent-quickstart.md) | English

## 1. Obtain the source

Check out the `main` branch of this repository following [source access](dev/build-and-release.md). Confirm the target phone and source version.

## 2. Install the entry point

For an agent supporting skills, copy the complete `tools/huanger/` folder to its supported skill directory and run:

```sh
python3 <skills-directory>/huanger/scripts/huanger_cli.py --version
```

Otherwise follow [CLI installation](computer-install.en.md). Use `py -3` on Windows. With only the Skill installed, replace `huanger` below with the full invocation of its bundled script.

## 3. Connect

Use the connection method the user picked on the phone (Settings › Connect a computer). The agent cannot see the phone: if the user has not said which one, ask once; do not guess.

1. USB: use authorized ADB.
   ```sh
   huanger devices --json
   huanger connect --device SERIAL --json
   ```
   With more than one phone online, ask the user which one and keep using it.
2. Wi-Fi / private VPN: use the HTTP address and token file path the user gives you (read the token from the file only; never show it):
   ```sh
   huanger --url http://PHONE:8765 --token-file /path/to/token doctor --json
   ```

State `unauthorized`: ask the user to allow USB debugging on the phone. `offline`: ask them to replug the cable. Connection information unreadable (`connection_info`): ask them to unlock the phone and open Huanger once, then run `connect` again.

## Notes

- Do not submit phone tasks; never print or echo the token.
- A successful `connect` / `doctor` only proves connectivity, not that a task will succeed.
