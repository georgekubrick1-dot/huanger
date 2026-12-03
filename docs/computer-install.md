# 电脑端 CLI / Skill

> **已删除（0.5.4 起）**：为防止群控和批量操作，闲晃不再提供电脑连接（MCP / CLI / USB 启动），本页仅作历史记录。

简体中文 | [English](computer-install.en.md)

## 开始之前

使用 Python 3.10+，USB 连接另需 ADB。手机安装认可的 APK、登录闲晃账号；操作手机 App 时再完成[手机设置](setup-guide.md)。电脑工具与手机 APK 分别安装和升级。

工具从公司授权的源码检出目录或交付源码包安装，选择与手机端相符的代码版本。仓库取用方法见[构建说明](dev/build-and-release.md)。不要将产品网站地址当作 Git 或源码压缩包下载地址。

## CLI：安装、升级与卸载

在源码根目录执行：

```sh
python3 -m venv .venv-cli
.venv-cli/bin/python -m pip install ./tools/huanger
.venv-cli/bin/huanger --version
```

Windows 使用 `.venv-cli\Scripts\python.exe` 和 `.venv-cli\Scripts\huanger.exe`。下文 `huanger` 指该环境中的命令，也可激活环境后使用。

更新或回退时，先取得目标版本源码，再用同一解释器执行 `-m pip install --force-reinstall ./tools/huanger`。卸载执行 `-m pip uninstall huanger-phone-cli`，不会删除手机数据。

## Skill：安装、升级与卸载

将源码里的整个 `tools/huanger/` 目录复制到 Agent 支持的技能目录，子目录命名为 `huanger`，保留 SKILL.md、scripts 和 LICENSE。若需来源声明，同时带上源码根目录的 NOTICE。

```sh
python3 <技能目录>/huanger/scripts/huanger_cli.py --version
```

Windows 用 `py -3`。更新时先将旧目录移出技能目录备份，再复制新目录；卸载仅删除该技能目录。重新开始 Agent 会话以加载更改。Skill 优先使用已安装的 `huanger` 命令；更新 Skill 不会同时升级已安装 CLI。

## 装好之后：连接检查

只装了 Skill 时，下面的 `huanger` 换成 `python3 <技能目录>/huanger/scripts/huanger_cli.py`（Windows 用 `py -3`）。

经 USB 或已连接的无线 ADB：

```bash
huanger devices --json
huanger connect --device SERIAL --json
huanger doctor --device SERIAL --json
```

直接经 Wi-Fi／私有网络（先在手机的 设置 › 连接电脑 里开启网络访问）：

```bash
huanger --url http://PHONE:8765 --token-file /path/to/private-token-file doctor --json
```

**`connect` 和 `doctor` 成功不等于任务做成。** 它们只说明接口连得上、能读到设备状态；`doctor` 把模型配置记为 unverified，也不说明 Agent 已加载 Skill。要验证真实任务，用 `huanger task run` 派一个简单任务，再用 `huanger task wait` 看到 `done` 并核对结果，见[任务命令](cli.md#任务命令)。

| 现象 | 处理 |
| --- | --- |
| `incompatible_api` | 手机上的 APK 太旧，不带任务 API v1，更新 APK。 |
| `stale_connection` | 手机重启过，重新运行 `connect`。 |
| `device_selection` | 不止一台手机在线，用 `huanger devices` 查到序列号后加 `--device SERIAL`。 |
| `connection_info` | 读不到 Huanger 的连接信息（手机锁着、还没打开过 Huanger 等）：解锁手机、打开一次 Huanger 后再运行 `connect`。 |
| `adb` / `adb_unavailable` | 确认 adb 在 PATH 里、手机在 `adb devices` 里显示为 `device`，在手机上打开一次 Huanger 后再运行 `connect`。 |
| Agent 看不到 Skill | 检查是否多嵌套了一层文件夹、`scripts/` 是否一起复制，然后重开会话。 |

卸载电脑端工具不会删除手机数据，也不会关闭手机上的电脑连接。要停止远程访问，在手机的 设置 › 连接电脑 里关闭对应开关。
