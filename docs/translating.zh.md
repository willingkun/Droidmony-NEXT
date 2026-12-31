# 翻译方法

[English](translating.md) · [日本語](translating.ja.md)

每种语言对应一个文件。只需浏览器即可翻译，无需构建。

| 语言 | 文件 |
|---|---|
| 英文（原文） | [`app/src/main/res/values/strings.xml`](../app/src/main/res/values/strings.xml) |
| 日文 | [`app/src/main/res/values-ja/strings.xml`](../app/src/main/res/values-ja/strings.xml) |
| 简体中文 | [`app/src/main/res/values-zh-rCN/strings.xml`](../app/src/main/res/values-zh-rCN/strings.xml) |
| 繁体中文（台湾） | [`app/src/main/res/values-zh-rTW/strings.xml`](../app/src/main/res/values-zh-rTW/strings.xml) |
| 阿拉伯文 | [`app/src/main/res/values-ar/strings.xml`](../app/src/main/res/values-ar/strings.xml) |

## 修改译文

在GitHub上打开文件，点按铅笔按钮，修改文字，然后作为Pull Request提交。

## 添加语言

1. 打开英文文件，复制全部内容。
2. 在GitHub上选择“Add file”→“Create new file”，将文件命名为`app/src/main/res/values-XX/strings.xml`。`XX`是语言代码：韩文为`values-ko`，法文为`values-fr`。需要指定地区时，巴西葡萄牙文为`values-pt-rBR`，繁体中文为`values-zh-rTW`。
3. 粘贴并翻译，然后作为Pull Request提交。

应用的语言列表会自动加入该语言。不必全部翻译：删除尚未翻译的行，应用会以英文显示这些内容。

## 哪些需要翻译

```xml
<!-- %1$s: a size, like 7 GB -->
<string name="creating_a_container_takes_make">Creating a container takes %1$s. Make some space first.</string>
```

- 只翻译`>`与`</string>`之间的文字，不要修改`name`。
- 删除带有`translatable="false"`的行。
- `%1$s`、`%2$s`由应用填入具体的值，必须全部保留，顺序可以按语言调整。英文文件在文字上方注明了它们的含义。
- `'`写作`\'`，`"`写作`\"`，换行写作`\n`，`&`写作`&amp;`，`<`写作`&lt;`。含有值的文字中，百分号写作`%%`。
- `<plurals>`是随数量变化的文字。请写出该语言具有的形式：`zero`、`one`、`two`、`few`、`many`；`other`必不可少。中文只需要`other`。
- Android的按钮和设置名称，请与Android中的写法保持一致。

## 检查

提交Pull Request后，GitHub会自动检查。如果缺少值或符号有误，会显示对应文字的名称。在自己的电脑上可以运行：

```bash
python3 tools/texts.py
```

指定语言后，会列出尚未翻译的文字：

```bash
python3 tools/texts.py ja
```
