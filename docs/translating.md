# Translating Droidmony

[日本語](translating.ja.md) · [简体中文](translating.zh.md)

Each language is one file, and a browser is enough to translate it. Nothing has to be built.

| Language | File |
|---|---|
| English, the source | [`app/src/main/res/values/strings.xml`](../app/src/main/res/values/strings.xml) |
| Japanese | [`app/src/main/res/values-ja/strings.xml`](../app/src/main/res/values-ja/strings.xml) |
| Chinese (Simplified) | [`app/src/main/res/values-zh-rCN/strings.xml`](../app/src/main/res/values-zh-rCN/strings.xml) |
| Chinese (Traditional, Taiwan) | [`app/src/main/res/values-zh-rTW/strings.xml`](../app/src/main/res/values-zh-rTW/strings.xml) |
| Arabic | [`app/src/main/res/values-ar/strings.xml`](../app/src/main/res/values-ar/strings.xml) |

## Correct a translation

Open the file on GitHub, press the pencil, change the text and send it as a pull request.

## Add a language

1. Open the English file and copy all of it.
2. On GitHub choose "Add file" → "Create new file" and name it `app/src/main/res/values-XX/strings.xml`. `XX` is the language's code: `values-ko` for Korean, `values-fr` for French. With a region it is `values-pt-rBR` for Brazilian Portuguese or `values-zh-rTW` for Traditional Chinese.
3. Paste, translate, and send it as a pull request.

The app then offers the language by itself. It need not be complete: leave out the lines you have not translated, and the app shows those in English.

## What to translate, and what not

```xml
<!-- %1$s: a size, like 7 GB -->
<string name="creating_a_container_takes_make">Creating a container takes %1$s. Make some space first.</string>
```

- Translate only the text between `>` and `</string>`. The `name` stays.
- Leave out the lines with `translatable="false"`.
- `%1$s` and `%2$s` are values that the app puts in. Keep each of them, in the order your language needs. The English file says above the text what they are.
- Write an apostrophe as `\'`, a double quote as `\"`, a line break as `\n`, `&` as `&amp;` and `<` as `&lt;`. In a text with values, a percent sign is `%%`.
- `<plurals>` are texts that depend on a number. Give the forms your language has: `zero`, `one`, `two`, `few`, `many`; `other` is always needed.
- Names of buttons and settings of Android are best written as Android itself has them in your language.

## The check

GitHub checks every pull request and names the text if a value is missing or a sign is wrong. On your own computer:

```bash
python3 tools/texts.py
```

This names what is not translated yet, here for Japanese:

```bash
python3 tools/texts.py ja
```
