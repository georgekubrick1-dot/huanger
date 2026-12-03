<!-- translated-from: README.md @ 3b2400dda276 -->

# 晃兒（Huanger）

閒晃的 Android 智能助理，由愛連客智能科技（上海）有限公司營運。應用名稱為「閒晃」，套件名稱為 `xianhuang.mobile`（0.5.0 之前為 `ai.xianhuang.agent`；程式碼命名空間仍是 `ai.xianhuang.agent`）。

0.7.2.11 · versionCode 135

[English](../../README.md) · [简体中文](README.zh-CN.md)

## 產品說明

支援手機 App、內建瀏覽器及本機檔案工作區。背景操作受系統權限和目標 App 限制，部分步驟需要人工接管。

## 開始使用

從[官方版本清單](https://xianhuang.fun/huanger)取得安裝包，登入閒晃帳號。手機安全副螢幕操作要求 Android 11+（外部已啟用本機 TCP），內建無線配對仍需 Android 12+，建議 Android 14+；一般安裝要求 Android 10+，Linux 環境要求 arm64-v8a。TCP 不加密，風險與限制見[設定指南](../setup-guide.md#两条连接路径)。小米／紅米應先開啟無障礙再配對。

## 內建能力

包括手機控制、網頁、檔案及計畫任務。最新知識清單見[簡體中文版](README.zh-CN.md)。

## 模型接入

官方模型經閒晃網關提供。自備模型另行設定，服務可用性與額度以帳號為準。記憶和已接受的個人技能可經公司服務同步；對話歷史保留在手機端。模型請求仍會傳送所需內容。

## 建置與驗證

使用 JDK 17、Android SDK 36 和 Gradle Wrapper。執行 `./gradlew :app:assembleDebug` 與 `./gradlew :core:test :app:testDebugUnitTest`。正式簽章由本機提供；perf 使用除錯簽章。建置成功不等於真機驗收通過。 Linux 執行環境的壓縮檔不在倉庫內：建置時從 `gradle.properties` 的 `huangerRuntimeUrl` 下載並核對 SHA-256。自行建置的安裝包不是官方版本：後端位址預設為占位位址，登入、官方模型、同步與會員需自備後端並以 `-PhuangerApi=` 指定；第三方 SDK 憑據、群組 QR 碼與活動截圖均未隨倉庫提供。

## 倉庫結構

`app/` 為 Android 宿主，`core/` 為核心引擎，`tools/` 為電腦、中繼與執行環境工具。

## 文件與維護

參閱[使用文件](../README.md)、[工程文件](../dev/README.md)及[協作流程](../../.github/CONTRIBUTING.zh-CN.md)。問題交由[幫助與支援](https://xianhuang.fun/support.html)處理。

## 授權條款

見 [LICENSE](../../LICENSE)、[NOTICE](../../NOTICE)及[第三方聲明](../../licenses/THIRD_PARTY_NOTICES.md)。必要來源聲明隨 App 資源提供。「閒晃」「晃兒」的名稱、標誌、吉祥物等品牌素材不隨 Apache-2.0 授權，見[商標與品牌素材說明](../../TRADEMARKS.md)。
