# 翻訳のしかた

[English](translating.md) · [简体中文](translating.zh.md)

言語ごとに1つのファイルになっています。翻訳はブラウザだけででき、ビルドは必要ありません。

| 言語 | ファイル |
|---|---|
| 英語（翻訳元） | [`app/src/main/res/values/strings.xml`](../app/src/main/res/values/strings.xml) |
| 日本語 | [`app/src/main/res/values-ja/strings.xml`](../app/src/main/res/values-ja/strings.xml) |
| 中国語（簡体字） | [`app/src/main/res/values-zh-rCN/strings.xml`](../app/src/main/res/values-zh-rCN/strings.xml) |
| 中国語（繁体字・台湾） | [`app/src/main/res/values-zh-rTW/strings.xml`](../app/src/main/res/values-zh-rTW/strings.xml) |
| アラビア語 | [`app/src/main/res/values-ar/strings.xml`](../app/src/main/res/values-ar/strings.xml) |

## 訳を直す

GitHubでファイルを開き、鉛筆のボタンを押して文章を直し、プルリクエストとして送ってください。

## 言語を追加する

1. 英語のファイルを開き、全体をコピーします。
2. GitHubの「Add file」→「Create new file」で、`app/src/main/res/values-XX/strings.xml` という名前のファイルを作ります。`XX` は言語のコードです。韓国語は `values-ko`、フランス語は `values-fr` です。地域も指定する場合は、ブラジルのポルトガル語なら `values-pt-rBR`、中国語の繁体字なら `values-zh-rTW` とします。
3. 貼り付けて翻訳し、プルリクエストとして送ってください。

アプリの言語の一覧には自動で追加されます。全部を訳す必要はありません。訳していない行を消しておくと、アプリではその部分が英語で表示されます。

## 訳すところ、訳さないところ

```xml
<!-- %1$s: a size, like 7 GB -->
<string name="creating_a_container_takes_make">Creating a container takes %1$s. Make some space first.</string>
```

- 訳すのは `>` と `</string>` の間の文章だけです。`name` は変えないでください。
- `translatable="false"` と書かれた行は消してください。
- `%1$s` や `%2$s` には、アプリが値を入れます。すべて残してください。順番は言語に合わせて入れ替えられます。何が入るかは、英語のファイルで文章の上に書いてあります。
- `'` は `\'`、`"` は `\"`、改行は `\n`、`&` は `&amp;`、`<` は `&lt;` と書きます。値が入る文章では、`%` を `%%` と書きます。
- `<plurals>` は、数によって形が変わる文章です。`zero`、`one`、`two`、`few`、`many` のうち、その言語にある形を書いてください。`other` は必ず必要です。日本語は `other` だけです。
- Androidのボタンや設定の名前は、Androidでの表記に合わせてください。

## 確認

プルリクエストを送ると、GitHubが自動で確認します。値の抜けや記号の間違いがあれば、その文章の名前が表示されます。手元のパソコンでは、次のコマンドで確認できます。

```bash
python3 tools/texts.py
```

言語を指定すると、まだ訳されていない文章が表示されます。

```bash
python3 tools/texts.py ja
```
