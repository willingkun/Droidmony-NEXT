# 参加のしかた

[English](CONTRIBUTING.md) · [简体中文](CONTRIBUTING.zh.md)

どこでも、日本語、英語、中国語のどれでも書けます。

| 内容 | 送り先 |
|---|---|
| 不具合 | [issue「不具合」](https://github.com/willingkun/Droidmony-NEXT/issues/new?template=1-bug.yml)。ログを付けてください |
| 要望 | [issue「要望」](https://github.com/willingkun/Droidmony-NEXT/issues/new?template=2-request.yml) |
| スマホで試した結果 | [issue「動作報告」](https://github.com/willingkun/Droidmony-NEXT/issues/new?template=3-phone.yml) |
| 翻訳 | [翻訳のしかた](docs/translating.ja.md) |
| 質問 | [Discussions](https://github.com/willingkun/Droidmony-NEXT/discussions) |
| 脆弱性 | [非公開で報告](SECURITY.md#セキュリティ) |

## issueの進み方

1. **`needs triage`**：まだ誰も確認していません。
2. **`needs info`**：情報が足りません。質問をコメントに書いてあります。回答するとラベルが外れます。3週間回答がなければ、その1週間後に閉じます。閉じたあとでも再開できます。
3. **`confirmed`**：不具合を再現できた、または要望を受け入れた状態です。`area:` のラベルで担当する部分を示します。
4. 対応した変更が入ると閉じます。**`duplicate`**（重複）、**`wontfix`**（対応しない。理由を書きます）、**`HarmonyOS`**（HUAWEIの実機でも同じ、またはHUAWEIの実機が必要）として閉じる場合もあります。

空いた時間に開発しているため、対応の時期は約束できません。

## プルリクエスト

- **大きな変更**は、作業が無駄にならないように、先にissueで相談してください。小さな修正は直接送ってかまいません。
- **ビルド**の方法は [docs/building.md](docs/building.md)、仕組みは [docs/how-it-works.md](docs/how-it-works.md)（どちらも英語）にあります。
- **1つのプルリクエストには、1つの話題だけ**を入れてください。変更の理由と、試した機種も書いてください。実機で試していない場合は、そう書いてあれば十分です。
- **テスト**：Androidに依存しない処理は `shared/` に置き、テストを付けてください。
- **アプリの文章**はコードに書かず、`app/src/main/res/values/strings.xml`（英語）と `values-*/strings.xml`（ほかの言語）に書いてください。新しい文章には英語が必要です。ほかの言語は、書けるものだけでかまいません。書き方は[翻訳のしかた](docs/translating.ja.md)にあります。
- **すでにあるコンテナを壊さない**でください。コンテナの作りが変わる場合は、`Upgrade.kt` に変換処理を追加します。リリース済みの変換処理は変更しないでください。
- プルリクエストは、GitHubが自動でビルドとテストをします。それが通り、管理者が内容を確認したら、1つのコミットにまとめて取り込みます。

## 受け取れないもの

- HUAWEIのファームウェアなど、公開が許されていないもののファイル、鍵、逆コンパイルしたコード。動作を説明した文章は歓迎します。
- ライセンスがAGPL-3.0と両立しないコード。両立するものは [THIRD_PARTY.md](THIRD_PARTY.md) に書いてください。ライブラリはアプリ内のライセンス一覧にも必要です（`sh tools/licenses.sh` で確認できます）。
- HUAWEIの実機から取り出した鍵や証明書、またはそれを偽造したもの。

送ってもらった変更は、ほかの部分と同じく [AGPL-3.0](LICENSE) で公開します。[行動規範](CODE_OF_CONDUCT.md)も読んでください。
