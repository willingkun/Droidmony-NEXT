<p align="center">
  <img src="docs/header.svg" alt="Droidmony" width="880">
</p>

<p align="center">
  HarmonyOSをAndroidスマホで動かすアプリです。rootも仮想マシンも使いません。
</p>

<p align="center">
  <a href="#はじめかた">はじめかた</a> ·
  <a href="#仕組み">仕組み</a> ·
  <a href="docs/building.md">ビルド</a> ·
  <a href="README.md">English</a> ·
  <a href="README.zh.md">简体中文</a>
</p>

---

Droidmony-NEXT（[NarYuki/Droidmony](https://github.com/NarYuki/Droidmony) ベース）は、HUAWEI純正のHarmonyOS 7をAndroidスマホで起動します。プログラムはスマホのCPUで直接動き、カーネルの役目はランタイムが引き受けます。Pura 70 Pro+のHarmonyOSに加えて、MateBook ProのデスクトップHarmonyOSも動きます。

> **開発中です。** 動かない機能や表示の不具合が残っています。Qualcomm Snapdragon（Adreno）および Arm Mali / Immortalis CSF 搭載GPU（MediaTek Dimensity 9000–9500 など）に対応しています。Xiaomi 15T Pro（Dimensity 9400+、Immortalis-G925）では起動し、ロック画面・ホーム画面・設定が正しく描画されます。ほかの機種の状況は [docs/mali.md](docs/mali.md) をご覧ください。パッケージ名は `com.harmory.kun` で、上流版 `moe.n4tsu.ash` と共存できます。

## できること

- **複数のコンテナ。** スマホ用とデスクトップ用のHarmonyOSを並べて、アプリもデータも別々に持てます。
- **GPU描画。** 画面、ガラス表現、WebGLをスマホのGPUで描きます。120Hzの画面にも対応しています。
- **音とカメラ。** HarmonyOSから、Androidのスピーカー、マイク、カメラを使えます。
- **Androidと連動。** ネットワーク、SIMの状態、電池、画面の明るさ、時計、タイムゾーンはAndroidに合わせて変わります。
- **AppGallery 不要の `.hap` サイドロード。** 未署名のパッケージも端末上で署名してインストールできます。複数ファイル選択・専用インポートフォルダ一括転送（`tools/sideload_push.py`）・LAN ブラウザ転送に対応し、権限プレビュー・ACL 切替を備えています。
- **端末ファイル管理と直接連携。** コンテナ内のダウンロード・書類を端末の `Download/HarmonyOS/` へリアルタイム双方向同期し、システム標準 `DocumentsProvider` にも対応します。
- **ローカルファームウェアの自動検出と移行。** 7〜12 GB のローカル zip を自動検出・再開ダウンロード・再利用でき、再インストール時の再ダウンロードを防ぎます。
- **システムの編集。** 型番やシリアル番号を変えたり、rootシェルやログ、HUAWEI純正のリカバリーを開いたりできます。
- **3本指メニュー。** 上からスワイプすると、PC配列のキーボード、パフォーマンス表示、電源メニューが出ます。画面上のボタンでも開けます。

## 未対応・これから

これから取り組みたいものです。順番は決めていません。協力も歓迎します。

- **Adreno と CSF 世代 Mali 以外の GPU。** Xclipse や PowerVR を積んだスマホと、`drivers/kbase.h` が必要とする CSF キューを持たない旧 Job Manager 世代 Mali（G57・G68・G77・G78 など）ではまだ動きません（[一覧](docs/mali.md)）。
- **AppGalleryからのダウンロード。** HUAWEIの実機だけが持つ証明書を求められるため、使えません。HUAWEI IDのログインはできます。アプリは `.hap` ファイルをDroidmonyからインストールできます。
- **通話とSMS。** SIMの状態は表示されますが、HarmonyOSから電話やSMSは使えません。
- **Bluetooth、NFC、位置情報。**
- **指紋認証。** モーションセンサーと振動はAndroidへのブリッジで動作します。
- **USB。** USB端子につないだ機器は、HarmonyOSからは見えません。キーボードとマウスだけは、Android経由で使えます。デバッグはWi-Fi経由だけで、まだ十分に試していません。
- **スリープ中のアラーム。** HarmonyOSからAndroidのスリープを解除できません。
- **HarmonyOS内からのシステム更新。** 正しく更新できるかどうかは、まだ確認していません。
- **カメラの撮影モード。** ポートレート、夜景、プロの各モードで撮っても、通常の写真と同じ仕上がりになります。
- **HDR。** オンにできますが、まだ試験中です。
- **複数コンテナの同時起動。** コンテナはいくつでも作れますが、動かせるのは1つずつです。
- **ほかの機種のファームウェア。** 試したのはPura 70 Pro+とMateBook Proだけです。

## 仕組み

HarmonyOSのプロセスは、1つずつがアプリの中の普通のLinuxプロセスとして動きます。Androidのカーネルに無い機能や、アプリには許されないシステムコールは、Droidmonyのランタイムが代わりに処理します。

描画はMesaのTurnip（Adreno）またはPanVK（Mali / Immortalis CSF）ドライバにHarmonyOS用の層を重ねて、スマホのGPUに渡します。画面、タッチ、音、動画、カメラ、Wi-Fi、SIMは専用のドライバがAndroidにつなぎます。

詳しくは [docs/how-it-works.md](docs/how-it-works.md)（英語）へ。

## はじめかた

1. [リリース](https://github.com/willingkun/Droidmony-NEXT/releases/latest)からAPKをダウンロードして、インストールします。[自分でビルド](docs/building.md)することもできます。
2. Droidmonyを開き、初回セットアップで電池とプロセス数の制限を外します。HarmonyOSは100個以上のプロセスを使います。
3. コンテナを作ります。ファームウェアはアプリがHUAWEIのサーバーからダウンロードします（7GB、デスクトップは12GB）。手持ちのアップデートファイルも使えます。
4. 起動して、初期設定を進めます。

Android 12以降、カーネル4.19以上が必要です。コンテナの作成には13GB、デスクトップは22GBの空き容量が必要です。

## 参加する

不具合、要望、スマホでの動作報告は[issue](https://github.com/willingkun/Droidmony-NEXT/issues/new/choose)へ、質問は[Discussions](https://github.com/willingkun/Droidmony-NEXT/discussions)へお願いします。プルリクエストの送り方は[CONTRIBUTING.ja.md](CONTRIBUTING.ja.md)にあります。アプリの翻訳も受け付けています（[翻訳のしかた](docs/translating.ja.md)）。脆弱性は[非公開で報告](SECURITY.md#セキュリティ)してください。

## 権利表記

Droidmonyは独立したプロジェクトで、HuaweiやGoogleとは関係ありません。HarmonyOS、HUAWEI、Pura、MateBook、AppGalleryはHuaweiの商標、AndroidはGoogle LLCの商標です。このリポジトリにHUAWEIのファームウェアは含まれていません。

アイコンのドロイドは、Googleが作成・公開したAndroidロボットを改変したもので、[クリエイティブ・コモンズ 表示3.0](https://creativecommons.org/licenses/by/3.0/)に従って使っています。

## ライセンス

[AGPL-3.0](LICENSE)。他の人の成果物はそれぞれのライセンスに従います（[THIRD_PARTY.md](THIRD_PARTY.md)）。

## 謝辞

Droidmony-NEXTはNarYuki氏による[Droidmony](https://github.com/NarYuki/Droidmony)をベースとしており、同プロジェクトは[iDroid](https://github.com/tiann/iDroid)に着想を得ています。関係者の皆様に心から感謝いたします。

Mali GPUへの移植は[adamk324](https://github.com/adamk324)によるものです。MesaのPanVKと、Armのカーネルドライバ向けの[panvk-kbase-android](https://github.com/zenithblue-oss/panvk-kbase-android)のパッチを土台にしています。
