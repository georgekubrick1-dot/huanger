<!-- translated-from: README.md @ 3b2400dda276 -->

# Huanger（晃儿）

闲晃の Android エージェント。運営会社は爱连客智能科技（上海）有限公司です。アプリ名は「闲晃」、パッケージ名は `xianhuang.mobile` です(0.5.0 より前は `ai.xianhuang.agent`。コードの名前空間は引き続き `ai.xianhuang.agent`)。

0.7.2.11 · versionCode 135

[English](../../README.md) · [简体中文](README.zh-CN.md)

## 概要

スマートフォンのアプリ、内蔵ブラウザ、ファイル作業領域を操作します。バックグラウンド動作は権限や対象アプリに依存し、手動操作が必要な場合があります。

## 使い始める

[リリース情報](https://xianhuang.fun/huanger)から承認された APK を入手し、闲晃アカウントでログインします。インストールは Android 10+、安全な副画面操作は外部で有効化したローカル TCP を使う場合 Android 11+、内蔵無線ペア設定は引き続き Android 12+（14+ 推奨）です。Linux は arm64-v8a が必要です。TCP は暗号化されません。[設定ガイド](../setup-guide.en.md#two-connection-paths)を参照してください。Xiaomi / Redmi ではペア設定より先にユーザー補助を有効にします。

## 内蔵機能

アプリ操作、ウェブ、ファイル、予約タスクに対応します。知識の一覧は[英語版](../../README.md)を参照してください。

## モデル接続

公式モデルは会社のゲートウェイ経由です。独自モデルは別途設定します。利用権限と制限はアカウントによります。メモリと承認済みの個人スキルはサーバー同期の対象です。会話履歴は端末に保存されますが、モデルへの入力内容は送信されます。

## ビルドと検証

JDK 17、Android SDK 36、Gradle Wrapper を使用します。`./gradlew :app:assembleDebug` と `./gradlew :core:test :app:testDebugUnitTest` を実行してください。正式署名はローカルで管理し、perf はデバッグ署名です。実機検証は別途必要です。 Linux ランタイムのアーカイブはリポジトリに含まれません。ビルド時に `gradle.properties` の `huangerRuntimeUrl` からダウンロードし、SHA-256 を検証します。このツリーからビルドしたものは公式アプリではありません。バックエンドの既定アドレスはプレースホルダーで、サインイン・公式モデル・同期・会員機能には独自のバックエンドを用意し `-PhuangerApi=` で指定する必要があります。サードパーティ SDK の認証情報、グループ QR コード、キャンペーンのスクリーンショットは含まれていません。

## リポジトリ構成

`app/` は Android、`core/` はエンジン、`tools/` は PC・中継・実行環境ツールです。

## 文書と保守

[利用ガイド](../README.en.md)、[開発ガイド](../dev/README.en.md)、[変更手順](../../.github/CONTRIBUTING.md)を参照してください。問い合わせは[サポート](https://xianhuang.fun/support.html)へ送ってください。

## ライセンス

[LICENSE](../../LICENSE)、[NOTICE](../../NOTICE)、[第三者ライセンス](../../licenses/THIRD_PARTY_NOTICES.md)を参照してください。必要な出典表示はアプリのリソースにも含まれます。「闲晃」「Huanger」の名称、ロゴ、マスコットなどのブランド素材は Apache-2.0 の対象外です。[TRADEMARKS](../../TRADEMARKS.md) を参照してください。
