#!/bin/sh
# draft.sh TAG [OWNER/NAME]: is there a draft of this release on GitHub, with a text that the app can show? Its text is what gets published (docs/releasing.md)
# Drafts are only seen by those who may write to the repository: the owner, and the job in .github/workflows/release.yml that publishes
cd "$(dirname "$0")/.." || exit 1; T=$1; R=$2
D=$(gh release view "$T" ${R:+-R "$R"} --json isDraft --jq .isDraft 2> /dev/null) || { echo "there is no draft of $T on GitHub, or gh may not see it"; exit 1; }
[ "$D" = true ] || { echo "$T is published already"; exit 1; }
F=$(gh release view "$T" ${R:+-R "$R"} --json body --jq .body | tr -d '\r' | python3 tools/notes.py --page -) || { echo "the draft of $T has not the form the app can show: $F"; exit 1; }
echo "the draft of $T can be published"
