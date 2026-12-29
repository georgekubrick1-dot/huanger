# 用电脑上的 AI 助手安装 Huanger

简体中文 | [English](install-with-agent.en.md)

这份文档是写给**电脑上能执行命令的 AI 助手**看的：手机用 USB 连着电脑，助手照着下面的步骤，用 adb 把 Huanger 装到手机上并做好设置。人也可以照着做，每条命令都能直接复制。

本指南首先处理手机 APK。手机已经设置好、只需电脑接入时，直接按 [CLI / Skill 安装指南](computer-install.md)或 [MCP 指南](mcp.md)配置所选入口，无需重做手机安装和授权。下面第 10 步也只在用户要求电脑访问时执行。

如果你是用户：把手机用数据线连上电脑，在手机上打开 USB 调试（开发者选项里，本文没写到的开关不要动，有的会清除手机数据），然后把这句话发给电脑上的 AI 助手：

```
请按交付源码中的 docs/install-with-agent.md，帮我把闲晃安装到通过 USB 连接的安卓手机。
```

如果你是 AI 助手：先读完「规则」，需要安装和设置手机时再从第 1 步开始；仅需电脑接入时按上面的入口执行。

## 规则

1. **只安装和设置 Huanger。** 只做本文写到的事，不顺手做别的。
2. **不碰无关的系统设置。** 不改锁屏、屏幕超时、显示、声音、网络、开发者选项里的其他开关等任何本文没写到的设置。
3. **不卸载任何手机 App，不清除手机应用数据。** 连 Huanger 自己也不行。需要卸载时，说明原因，让用户自己决定、自己动手。
4. **不碰用户的模型 API Key。** 不向用户索要，不替用户输入，不通过 adb 发送。Key 由用户在 Huanger 里自己填。
5. **需要在手机上点的时候，停下来告诉用户。** 说清楚屏幕上会出现什么、该点哪个按钮，等用户说好了再继续。
6. **每一步先用用户的语言简短说明要做什么、为什么。** 命令失败时，把错误原文给用户看，再说可能的原因。
7. 下面的命令按类 Unix 的 shell 写（macOS、Linux、Windows 上的 WSL 或 Git Bash）。在 Windows 的 PowerShell 里，按同样的意思改写即可。

下文把包名写作 `xianhuang.mobile`（0.5.0 以前的旧版是 `ai.xianhuang.agent`）。

## 第 1 步：检查前提条件

### 1.1 adb

```
adb version
```

成功：输出 `Android Debug Bridge version ...`。

找不到 adb 时，告诉用户去安卓开发者网站下载「SDK Platform-Tools」（有 Windows、macOS、Linux 三个版本），解压后把目录加进 PATH；也可以用系统自带的包管理器安装 platform-tools。装好后重新检查。

### 1.2 手机已连接、已授权

```
adb devices
```

成功：列表里**正好一台**设备，状态是 `device`。

- 状态是 `unauthorized`：请用户看手机屏幕，在「允许 USB 调试吗？」的弹框里点「允许」（可以勾上「一律允许这台计算机」），然后重新运行 `adb devices`。
- 列表是空的：请用户确认数据线能传数据（有的线只能充电），手机上已经打开「开发者选项」和「USB 调试」，并把 USB 用途选成「文件传输」再试。打开 USB 调试的方法见[手机操作设置指南](setup-guide.md)的第 1、2 步。
- 有多台设备：请用户只留要装 Huanger 的那一台，或者问清是哪一台，之后每条命令都写成 `adb -s <序列号> ...`。

### 1.3 安卓版本

```
adb shell getprop ro.build.version.sdk
```

- 小于 29（安卓 10 以下）：装不上。告诉用户这台手机的系统版本太旧，停止。
- 29（安卓 10）：能装；聊天、网页和文件可用。helper 与画面不等于安全副屏自动化，手机 App 自动操作仍拒绝。
- 30（安卓 11）：安全副屏操作可用本机 TCP 路径，前提是外部已激活端口并允许 App 自己的 RSA 密钥；内置无线配对仍不可用。只连接本机，不从 USB 直接启动 helper。
- 31 到 33（安卓 12、13）：可选内置无线配对或显式本机 TCP。安卓 11–13 后台操作可能影响主屏输入焦点，34+（安卓 14+）更好。流程和风险见[设置指南](setup-guide.md#两条连接路径)。

### 1.4 处理器架构

```
adb shell getprop ro.product.cpu.abi
```

- `arm64-v8a`：Linux 沙箱可用。
- 其他值：Huanger 照常能装能用，只是没有 Linux 沙箱（设置里会显示「此设备不支持」）。告诉用户一声即可，继续。

## 第 2 步：取得并核对 APK

从[闲晃官方版本清单](https://xianhuang.fun/huanger)取得认可的 APK，或使用已交付的安装包。自动化查询使用公司网关版本清单：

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

按设备架构选择完整 APK：arm64-v8a 可选 `-arm64.apk`，其他设备选通用包。下载地址取清单对应附件的 `browser_download_url`，不可按文件名猜地址。下载后核对大小、SHA-256、包名 `xianhuang.mobile` 与签名，再将文件命名为 `Huanger.apk` 供下文使用。不要打印重定向后的临时签名地址。

清单不可用或缺少可核对的安装包时，请用户提供认可的 APK；不要回退到个人项目发行包。

## 第 3 步：安装

```
adb install -r Huanger.apk
```

成功：最后一行是 `Success`。

- 有的手机通过 USB 安装时，会在手机上弹出确认框。请用户看着手机，出现时点「允许」或「安装」。命令会等到用户点完。
- 失败时把错误原文给用户看。常见的：
  - `INSTALL_FAILED_UPDATE_INCOMPATIBLE`：手机上已经装了一份签名不同的 Huanger（比如自己编译的版本）。要装新的只能先卸载旧的，**旧的里面的对话和设置会丢**。说明这一点，问用户要不要自己去卸载；不要替用户卸载。用户卸载后再运行安装命令。
  - `INSTALL_FAILED_VERSION_DOWNGRADE`：手机上的 Huanger 比要装的更新，不用装了，直接到第 4 步。
  - `INSTALL_FAILED_USER_RESTRICTED` 或 `INSTALL_FAILED_ABORTED`：用户在手机上拒绝了，或者系统禁止通过 USB 安装。请用户在开发者选项里找「通过 USB 安装」之类的开关并打开（部分手机才有），然后重试。
  - `INSTALL_FAILED_INSUFFICIENT_STORAGE`：手机存储不够，请用户清理一些空间。

## 第 4 步：通知权限（安卓 13 及以上）

Huanger 用通知告诉用户任务进展、请用户接管。SDK 小于 33 时跳过这一步。

```
adb shell pm grant xianhuang.mobile android.permission.POST_NOTIFICATIONS
```

成功：没有输出。

## 第 5 步：打开 Huanger 的无障碍服务

只在用户需要手机 App 操作且系统为安卓 11+ 时执行；安卓 11 使用外部已激活的本机 TCP，安卓 12+ 也可无线配对。安卓 10 或只用聊天、网页和文件时跳过，不把无障碍未开启当成安装失败。

Huanger 靠无障碍服务读界面、做点按。通过 adb 直接写系统设置来打开它，原因是：不从应用商店安装的 App，用户在系统设置里手动打开无障碍时，常被系统以「受限制的设置」拦下；通过 adb 写入不会遇到这个问题。

Huanger 的无障碍服务组件名（来自 `app/src/main/AndroidManifest.xml` 里的 `HuangerAccessibilityService`）：

```
xianhuang.mobile/ai.xianhuang.agent.a11y.HuangerAccessibilityService
```

它和完整写法 `xianhuang.mobile/ai.xianhuang.agent.a11y.HuangerAccessibilityService` 是同一个；判断列表里有没有 Huanger 时，两种写法都要认。

**不要覆盖用户已经开着的其他无障碍服务。** 先读出现有列表，没有 Huanger 才在末尾加上（用冒号分隔），再写回去：

```
ME=xianhuang.mobile/ai.xianhuang.agent.a11y.HuangerAccessibilityService
CUR=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
echo "现有：$CUR"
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

成功：最后一行输出里有 Huanger 的组件，原来的那些服务也都还在。

说明：`settings get` 对从没写过的项输出 `null`，要当成空列表；写回时外面加单引号，是因为有的服务名里带 `$` 符号。

## 第 6 步：电池白名单

把 Huanger 加进系统的省电白名单，免得后台任务、定时任务被系统中途掐掉：

```
adb shell cmd deviceidle whitelist +xianhuang.mobile
```

成功：输出 `Added: xianhuang.mobile`（已经在里面时也一样）。
如果这台手机不认 `cmd`，改用 `adb shell dumpsys deviceidle whitelist +xianhuang.mobile`，效果相同。

检查：

```
adb shell cmd deviceidle whitelist | grep xianhuang.mobile
```

## 第 7 步：启动 Huanger 的手机助手

先打开一次 Huanger（所有用途都需要，用于初始化 App 和连接脚本）：

```
adb shell am start -n xianhuang.mobile/ai.xianhuang.agent.ui.MainActivity
```

也可以用 `adb shell monkey -p xianhuang.mobile 1`。第一次打开时 Huanger 会引导用户添加模型；可以先让用户点「稍后再说」之类的按钮跳过，模型放到第 8 步。

安卓 11 或只用聊天、网页和文件时，打开 App 后直接到第 8 步；手机助手只用于操作手机 App，不需要把「手机操作」设为就绪。

需要手机 App 操作时，Huanger 的内置助手借安卓调试功能启动。有两种方式，沿用用户已选的方式；未选择时说明区别：

- **A. 配对无线调试（推荐，一次设置）**：在手机上配对；保留相关授权、无线调试和网络条件满足时，可以在重启后自动恢复，不需要电脑。
- **B. 用 USB 启动**：插线运行一次，不用配对；每次手机重启后需要再连电脑运行（除非 A 已能自动恢复）。

也可以先用 B 启动，再配置 A 方便恢复。这里是 Huanger 为启动手机助手而配对，不会自动把电脑配到无线 ADB，也不会开启电脑访问；电脑接入见第 10 步。

### A. 配对无线调试

1. 打开无线调试：

   ```
   adb shell settings put global adb_wifi_enabled 1
   adb shell settings get global adb_wifi_enabled
   ```

   成功：第二条输出 `1`。手机要连着 Wi-Fi（不用能上网）。如果手机弹出「要允许在此网络上使用无线调试吗？」，请用户点「允许」，并勾上「始终允许在此网络上使用」。如果读回来又变成 `0`，多半是没连 Wi-Fi，或者用户没在弹框里允许。

2. 告诉用户：在 Huanger 里打开 设置 › 手机操作，进入「设置手机操作」向导（第一次打开 Huanger 时，设置模型之后也会进入它；向导没出现时，点设置页顶上状态卡片里的提示，或者点 设置 › 手机操作 › 重新配对）。向导会自己检查开发者选项、USB 调试和无线调试，已经打开的会自动打勾。

3. 配对要用户在手机上亲手完成：在系统的「无线调试」页里点「使用配对码配对设备」，把屏幕上的 6 位配对码填进 Huanger 的通知里（或者让 Huanger 自己读）。你没法替用户配对，等用户说配好了再继续。

4. 每一步怎么点、卡住了怎么办，请用户看[手机操作设置指南](setup-guide.md)。

### B. 用 USB 启动

前提：Huanger 至少打开过一次，它才会把启动脚本写到手机上。插着线时运行：

```
adb shell sh /sdcard/Android/data/xianhuang.mobile/files/usb-start.sh
```

- 提示文件不存在：先用上面的命令打开一次 Huanger，等几秒再试。还是没有的话，手机上的 Huanger 版本可能还不带这个功能，改用 A。
- 拔线后以手机里的助手状态为准；如果手机操作变为未就绪，重连电脑运行本命令，或用已配对的 A 恢复。
- 重启手机后，若 A 没有成功恢复助手，就需要再连电脑运行一次这条命令。

### 确认已经启动

请用户打开 Huanger 的设置，看顶上的状态卡片：「手机操作」显示可用（模型也配好时显示「模型已配置 · 手机操作可用」）。如果显示「手机操作还没准备好」，按上面的步骤重做，或者看下面的「常见问题」。

## 第 8 步：添加模型

告诉用户：在 Huanger 里打开 设置 › 模型，添加一个服务商并填入自己的 API Key，点「测试并保存」；或者在添加服务商那里点「使用 ChatGPT 继续」，用 ChatGPT 账号登录（需要 Plus 或 Pro）。

**这一步完全由用户在手机上操作。** 不要索要 Key，不要通过 adb 输入或发送 Key。

## 第 9 步：检查结果

```
adb shell dumpsys package xianhuang.mobile | grep versionName
adb shell settings get secure enabled_accessibility_services
```

成功：第一条显示当前安装的版本号；执行过第 5 步时，第二条应包含 Huanger 的组件。跳过手机操作设置时，不要求第二条出现该组件。

需要验收任务执行时，建议用户在 Huanger 里亲自发一条简单任务。已配置手机操作的用户可以试：

```
打开设置，告诉我安卓版本是多少
```

只配置聊天、网页和文件的用户可先问一个普通问题。没有执行任务时，结果应写「安装与设置已检查，任务执行未验证」。

## 第 10 步：从电脑使用（已删除）

0.5.4 起闲晃不再提供电脑连接（MCP / CLI / USB 启动），电脑不能远程操作这台手机。这一步跳过。

## 常见问题

| 现象 | 怎么办 |
|---|---|
| `adb devices` 里没有手机 | 换一根能传数据的线；手机上确认开了「USB 调试」；把 USB 用途选成「文件传输」；拔插一次。 |
| 状态是 `unauthorized` | 请用户在手机上的「允许 USB 调试吗？」弹框里点「允许」。没看到弹框：拔插一次，或者在开发者选项里点「撤销 USB 调试授权」后再插上。 |
| 安装被拦下 | 请用户看手机上有没有确认框；在开发者选项里打开「通过 USB 安装」之类的开关（如果有）。签名不同的报错见第 3 步，卸载由用户决定。 |
| 无障碍过一会儿又关了 | 再做一次第 5 步。配对过无线调试的话，Huanger 会自己把它重新打开（设置 › 恢复与修复 里默认开着）。 |
| 重启后手机助手没在运行 | 做过 A：连上 Wi-Fi 等一会儿，Huanger 会自己恢复；不行就在 设置 › 手机操作 里点「重新配对」。只做过 B：再连电脑运行一次第 7 步 B 的命令，或者改做 A。 |
| 无法访问下载服务 | 使用已核验的交付 APK，或从[官方版本清单](https://xianhuang.fun/huanger)获取，再按第 2 步核对。 |
| 无线调试打不开 | 手机要连着 Wi-Fi；在弹框里允许在此网络上使用无线调试。实在不行就用 B。 |
| MCP 客户端经 USB 连不上 Huanger（第 10 步） | 再运行一次 `adb forward tcp:8765 tcp:8765`（每次拔插数据线后都要）。手机重启过的话，再运行一次第 10 步打开的那条命令，并换上新令牌。 |
| MCP 手工转发报 `cannot bind`，或返回的不是 Huanger 的内容（第 10 步） | 电脑上 8765 端口被别的程序占了。换一个空闲端口转发，比如 `adb forward tcp:18765 tcp:8765`，配置里的地址改成 `http://127.0.0.1:18765/mcp`；手机那边不用改。 |

## 最后：给用户一份小结

全部做完后，用用户的语言告诉用户：

- **已经做好的**：当前 APK 版本；电脑接入选择了哪一种、实际装了哪些组件，CLI/Skill 的版本 tag 和安装位置，或 MCP 的目标客户端；分别说明安装、连接检查、Agent 的 Skill／MCP 工具加载、真实任务执行的验证结果。通知权限、无障碍、电池白名单和手机助手按实际所需范围报告，跳过或未验证的照实写明。
- **用户还要做的**：模型还没配置时在手机上添加；需要手机操作且选择 A 时完成配对，只用了 B 时提醒重启后重新启动助手。若要验证真实任务，由用户发送简单任务或按已授权范围验收。做了第 10 步的话：CLI/Skill 用户见[安装维护指南](computer-install.md)，ADB 方式在手机重启后重新运行 `connect`；MCP 用户说明客户端是否已加载、USB 拔插后需重新转发及重启后更新令牌。
