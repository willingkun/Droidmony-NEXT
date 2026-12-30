#!/bin/sh
# secrets.sh: gives GitHub Actions the key that releases are signed with (docs/releasing.md). Reads the key and the passphrase's file that local.env names; both go to GitHub encrypted and cannot be read there again
# They go into the environment "release", which waits for the owner's approval. As secrets of the whole repository, everybody who may push a branch could read them with a workflow of their own; if they still lie there they are removed
set -e; cd "$(dirname "$0")/.."; . tools/env.sh; need "the key" "$DROIDMONY_KEY"; need "the passphrase's file" "$DROIDMONY_KEY_PASS_FILE"
base64 < "$DROIDMONY_KEY" | tr -d '\n' | gh secret set DROIDMONY_KEY --env release; tr -d '\n' < "$DROIDMONY_KEY_PASS_FILE" | gh secret set DROIDMONY_KEY_PASS --env release
for s in DROIDMONY_KEY DROIDMONY_KEY_PASS; do if gh secret list --json name --jq '.[].name' | grep -qx $s; then gh secret delete $s; fi; done
echo "environment release:"; gh secret list --env release; echo "whole repository:"; gh secret list
