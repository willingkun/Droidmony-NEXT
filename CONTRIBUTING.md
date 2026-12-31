# Contributing

[日本語](CONTRIBUTING.ja.md) · [简体中文](CONTRIBUTING.zh.md)

English, Japanese and Chinese are all fine everywhere.

| You have | Where |
|---|---|
| a fault | [Issue: Something does not work](https://github.com/willingkun/Droidmony-NEXT/issues/new?template=1-bug.yml), with the logs |
| a wish | [Issue: Request](https://github.com/willingkun/Droidmony-NEXT/issues/new?template=2-request.yml) |
| tried it on a phone | [Issue: Report on a phone](https://github.com/willingkun/Droidmony-NEXT/issues/new?template=3-phone.yml) |
| a translation | [docs/translating.md](docs/translating.md) |
| a question | [Discussions](https://github.com/willingkun/Droidmony-NEXT/discussions) |
| a security problem | [in private](SECURITY.md) |

## What happens to an issue

1. **`needs triage`**: nobody has looked at it yet.
2. **`needs info`**: something is missing, and the question is in the comments. Your answer takes the label off. Without one for three weeks the issue is closed a week later; it can be opened again.
3. **`confirmed`**: the fault has been seen here, or the request is accepted. An `area:` label says which part it belongs to.
4. Closed with the change that settles it, or as **`duplicate`**, **`wontfix`** (with the reason) or **`HarmonyOS`** (it is the same on Huawei's own devices, or needs Huawei's hardware).

Droidmony is made in spare time, so there is no promise of when.

## Pull requests

- **Larger changes:** open an issue first, so that nobody works for nothing. Small corrections can come right away.
- **Building:** [docs/building.md](docs/building.md). How the parts work together: [docs/how-it-works.md](docs/how-it-works.md).
- **One subject per pull request.** Say why, and on which phone you tried it. "Not tried on a phone" is a useful answer too.
- **Tests:** logic without Android belongs into `shared/`, with a test.
- **Texts in the app** are in `app/src/main/res/values/strings.xml` (English) and `values-*/strings.xml` (the other languages), never in the code. A new text has to be there in English; add the languages you know. [docs/translating.md](docs/translating.md) says how.
- **Containers of users must survive.** If a container is built differently after your change, add a step to `Upgrade.kt`; never change one that was in a release.
- GitHub builds and tests every pull request. It is merged as one commit when that passes and the maintainer has read it.

## What cannot be taken

- Files, keys or decompiled code of HUAWEI's firmware or of any other proprietary source. Descriptions of how something behaves are welcome.
- Code whose licence does not go with the AGPL-3.0. What does is named in [THIRD_PARTY.md](THIRD_PARTY.md), and a library also in the app's list of licences (`sh tools/licenses.sh` checks it).
- Keys or certificates of genuine Huawei devices, or forged ones.

Your contribution comes under the [AGPL-3.0](LICENSE), like the rest. Please also read the [code of conduct](CODE_OF_CONDUCT.md).
