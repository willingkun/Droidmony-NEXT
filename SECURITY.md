# Security

[日本語](#セキュリティ) · [简体中文](#安全)

**Reporting.** Please use [Report a vulnerability](https://github.com/willingkun/Droidmony-NEXT/security/advisories/new) on GitHub, which only the maintainer can read, and not a public issue. Useful are the version, the steps, and what an attacker gains. You will be told whether it is accepted, and when the fix is out you are named in the advisory unless you do not want that. Please keep it to yourself until then, or for 90 days at most.

**Versions.** Only the newest release gets fixes.

**What counts**
- An app of HarmonyOS, a HAP or an update package reaches something of Android that Droidmony itself may not reach, or changes Droidmony's own files.
- Another Android app reads or changes a container or Droidmony's settings.
- Someone in the network gets Droidmony to take a changed firmware or package.
- The build or the release can be tampered with.

**What does not**
- Root inside a container. It is offered on purpose and has only the rights of an ordinary Android app.
- Faults of HarmonyOS itself: they belong to Huawei.

**What to know before using it**
- All containers and all their processes run with the rights of the one app Droidmony. HarmonyOS' own permissions and SELinux do not protect them from each other. Install nothing in a container that you would not trust with everything in it.
- The security chip is software. Its keys lie in the app's files, protected by Android's sandbox, not by hardware.

**Is an APK genuine?** Releases are signed with the certificate whose SHA-256 is

```
BA:FE:00:34:11:29:CB:9E:5A:88:29:D2:92:98:B9:EA:DC:49:93:22:EF:5C:E5:31:9B:37:C3:40:6A:CB:4F:2B
```

`apksigner verify --print-certs droidmony-VERSION.apk` shows it. `gh attestation verify droidmony-VERSION.apk --repo willingkun/Droidmony-NEXT` says from which commit GitHub built the file.

---

# セキュリティ

**報告のしかた。** 公開のissueではなく、GitHubの[Report a vulnerability](https://github.com/willingkun/Droidmony-NEXT/security/advisories/new)から送ってください。読めるのは管理者だけです。バージョン、再現手順、悪用されると何が起きるかを書いてもらえると助かります。受け付けるかどうかを返信し、修正を公開するときは、希望がなければお名前を載せます。修正の公開まで、長くても90日間は、内容を公開しないでください。

**対象のバージョン。** 修正するのは最新のリリースだけです。

**脆弱性として扱うもの**
- HarmonyOSのアプリ、HAP、アップデートパッケージが、Droidmonyに許されていないAndroidの機能やデータに届く。または、Droidmony自身のファイルを書き換えられる。
- ほかのAndroidアプリが、コンテナやDroidmonyの設定を読んだり変えたりできる。
- 通信経路にいる人が、改ざんしたファームウェアやパッケージをDroidmonyに渡せる。
- ビルドやリリースを改ざんできる。

**扱わないもの**
- コンテナの中のroot権限。意図して用意した機能で、普通のAndroidアプリと同じ権限しかありません。
- HarmonyOS自体の脆弱性。Huaweiに報告してください。

**使う前に知っておいてほしいこと**
- すべてのコンテナとそのプロセスは、Droidmonyという1つのアプリの権限で動きます。HarmonyOSの権限管理やSELinuxでは、コンテナやアプリをお互いから守れません。信用できないアプリをコンテナに入れないでください。
- セキュリティチップはソフトウェアで再現しています。鍵はアプリのファイルとして保存され、ハードウェアではなくAndroidのサンドボックスで守られます。

**APKが本物か確かめるには。** リリースは、上に書いたSHA-256の証明書で署名しています。`apksigner verify --print-certs` で確認できます。`gh attestation verify` を使うと、GitHubがどのコミットからビルドしたかも分かります。

---

# 安全

**报告方式。** 请不要提交公开的issue，而是使用GitHub的[Report a vulnerability](https://github.com/willingkun/Droidmony-NEXT/security/advisories/new)，只有维护者可以看到。请写明版本、重现步骤，以及被利用后会造成什么影响。我们会告知是否受理；发布修复时，除非您不希望，否则会在公告中署上您的名字。在修复发布之前，请不要公开内容，最长90天。

**支持的版本。** 只有最新版本会得到修复。

**属于安全漏洞的情况**
- HarmonyOS的应用、HAP或更新包能够访问Droidmony本身无权访问的Android功能或数据，或者能够修改Droidmony自身的文件。
- 其他Android应用能够读取或修改容器或Droidmony的设置。
- 处于网络通信路径上的人能够让Droidmony接受被篡改的固件或软件包。
- 构建或发布过程可以被篡改。

**不属于安全漏洞的情况**
- 容器内的root权限。这是有意提供的功能，只拥有普通Android应用的权限。
- HarmonyOS本身的漏洞。请报告给Huawei。

**使用前须知**
- 所有容器及其进程都以Droidmony这一个应用的权限运行。HarmonyOS的权限管理和SELinux无法使容器或应用彼此隔离。请不要在容器中安装不信任的应用。
- 安全芯片由软件实现。密钥保存在应用的文件中，由Android的沙盒而不是硬件保护。

**如何确认APK是真的。** 正式版本使用上文所列SHA-256对应的证书签名，可以用`apksigner verify --print-certs`确认。用`gh attestation verify`还可以查看GitHub是从哪个提交构建的。
