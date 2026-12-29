# APK 增量更新与 arm64 小包

0.7.1 起，检查更新可以只下补丁（XHDLT1）或只带 arm64-v8a 的小包，都失败时与以前一样下通用整包。为什么这样做见 [ADR 0051](../decisions/0051-APK增量更新与arm64小包.md)；后端接口合同以后端仓库 后端仓库 的 docs/huanger-app-update.md 为准。

## 链路

1. 新版 App 查 `/v1/huanger/app/latest` 时带 `caps=abi,xhdelta1`（`UpdateChecker`）。不带 `caps` 的旧版 App 与旧网关入口只拿到通用包，没有新字段。
2. 后端在开关 `app.arm64Apk`（默认开）打开时多给一个 `闲晃-v<版本>-arm64.apk`；在 `app.deltaUpdate`（默认关）打开时，每个安装包带 `patches`：`{from, from_version_code, name, browser_download_url, size, digest}`，`from` 是旧包的 `sha256:…`。补丁最多给最近 3 个旧版本。
3. App 按 `Build.SUPPORTED_ABIS` 选安装包（`Releases.kt`，arm64 设备选 arm64 小包，其余选通用包），再在这个安装包的 `patches` 里找 `from` 等于已装 APK 的 SHA-256 的补丁（`ApkDelta.choose`）。剩余空间要够放补丁 + 新包 + 20 MB。
4. 下补丁 → 核对补丁的大小与摘要 → 用已装 APK（`applicationInfo.sourceDir`）流式拼出新 APK（`ApkDelta.apply`，先写 `.part`，长度与 SHA-256 等于清单里新包的才改名）→ 照常走 `ApkIntegrity` 与安装前的包名、签名、版本检查（`ApkUpdater.installIntent`）。
5. 任何一步失败（补丁下载失败、摘要不对、旧包对不上、拼出的哈希不对、空间不够）：删补丁，立刻改下整包，并把这个新包的 SHA-256 记进 `apk-delta` 偏好的 `refused`，以后不再为它试补丁。

## 补丁格式 XHDLT1


头 96 字节：`magic "XHDLT1\0\0"`、`u16 版本=1`、`u16 标志（bit0=操作流 xz 压缩）`、`u32 保留`、`旧包 SHA-256（32 字节）`、`新包 SHA-256（32 字节）`、`u64 新包长度`、`u64 操作流长度`。

操作流（xz preset 6 压缩）按顺序拼出新包的每个字节：

| 操作 | 编码 | 含义 |
| --- | --- | --- |
| END | `0` | 结束 |
| COPY | `1, u64 旧包偏移, u64 长度` | 从旧包原样拷（没变的 zip 条目、目录等） |
| DATA | `2, u64 长度, 数据` | 新数据（变了的条目、中央目录、签名块） |
| BSDIFF | `3, u64 旧偏移, u64 旧长度, u64 新长度, u64 段数`，每段 `i64 x, i64 y, i64 z` + x 字节差值 + y 字节新增 | bsdiff 的控制/差值/新增三元组，只用于新旧都是 STORED、不小于 64 KiB 的条目（dex 等）；拼时差值与旧数据逐字节相加 |

生成端按 zip 条目对齐：条目名与本地头之后的原始字节都没变就 COPY，变了的 STORED 大条目试 BSDIFF、取 xz 之后更小的那种，其余 DATA。App 端 bspatch 是纯 Kotlin，没有新增 native 库或依赖（xz 解码用已有的 `org.tukaani:xz`），单个 BSDIFF 条目在内存里拼、上限 64 MiB。

