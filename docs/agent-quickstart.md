# 电脑 Agent 快速开始

简体中文 | [English](agent-quickstart.en.md)

## 1. 取得源码

按[构建说明](dev/build-and-release.md)检出本仓库的 `main` 分支，确认目标手机和源码版本。

## 2. 安装入口

支持 Skill 的 Agent：按自身技能目录规则，复制完整的 `tools/huanger/`，然后运行：

```sh
python3 <技能目录>/huanger/scripts/huanger_cli.py --version
```

否则按 [CLI 安装指南](computer-install.md)在虚拟环境安装。Windows 使用 `py -3`。下文 `huanger` 在仅安装 Skill 时替换为该 Skill 中脚本的完整调用。

## 3. 连接

按用户在手机上选的方式连接（设置 › 连接电脑）。Agent 看不到手机：用户没说用哪种时，问一次，不要猜。

1. USB：用已授权的 ADB。
   ```sh
   huanger devices --json
   huanger connect --device SERIAL --json
   ```
   不止一台在线时问用户用哪台，之后一直用这一台。
2. Wi-Fi / 私有 VPN：用用户给的 HTTP 地址和令牌文件路径（令牌只从文件读，不显示内容）：
   ```sh
   huanger --url http://PHONE:8765 --token-file /path/to/token doctor --json
   ```

状态 `unauthorized`：让用户在手机上允许 USB 调试。`offline`：让用户重新插拔数据线。读不到连接信息（`connection_info`）：让用户解锁手机、打开一次 Huanger，再运行 `connect`。

## 注意

- 不提交手机任务，不打印、不回贴令牌。
- `connect` / `doctor` 成功只说明连通，不代表任务能成功。
