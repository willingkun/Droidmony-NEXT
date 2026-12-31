#!/bin/sh
# github.sh: the settings of the repository on GitHub, as they are meant to be. Can be run again at any time; once more right after the repository has become public (docs/releasing.md)
cd "$(dirname "$0")/.." || exit 1; R=$(gh repo view --json nameWithOwner --jq .nameWithOwner) || exit 1; N=0
api() { what=$1; shift; if E=$(gh api "$@" 2>&1 > /dev/null); then echo "ok: $what"; else echo "NOT SET: $what: $E"; N=1; fi; }
label() { gh label create "$1" -R "$R" --color "$2" --description "$3" --force > /dev/null || N=1; }
label "needs triage" ededed "Nobody has looked at it yet / 未確認"
label "needs info" fbca04 "Waits for an answer / 回答待ち"
label "no answer" cfd3d7 "Closed soon without an answer / 回答がなければ閉じる"
label confirmed 0e8a16 "Seen here, or accepted / 再現した、または受け入れた"
label "phone report" 1d76db "How it runs on a phone / 動作報告"
label HarmonyOS c5def5 "The same on Huawei's devices, or needs them / HarmonyOS側の制限"
label regression b60205 "Worked in an earlier version / 以前は動いていた"
label dependencies 0366d6 "Newer versions of what is used / 依存関係の更新"
for a in app runtime drivers "security chip" build; do label "area: $a" bfd4f2 "Belongs to: $a / 担当する部分"; done; echo "ok: labels"
api "one commit per pull request, branches go when merged, questions into the discussions" -X PATCH "repos/$R" -F has_issues=true -F has_discussions=true -F has_wiki=false -F has_projects=false -F allow_squash_merge=true -F allow_merge_commit=false -F allow_rebase_merge=false -F delete_branch_on_merge=true -f squash_merge_commit_title=PR_TITLE -f squash_merge_commit_message=PR_BODY
api "warnings about dependencies" -X PUT "repos/$R/vulnerability-alerts"
api "pull requests that mend them" -X PUT "repos/$R/automated-security-fixes"
api "actions: only chosen ones, named by commit" -X PUT "repos/$R/actions/permissions" -F enabled=true -f allowed_actions=selected -F sha_pinning_required=true
api "actions: GitHub's and Gradle's" -X PUT "repos/$R/actions/permissions/selected-actions" -F github_owned_allowed=true -F verified_allowed=false -f 'patterns_allowed[]=gradle/actions/*'
api "actions: may only read unless they say otherwise" -X PUT "repos/$R/actions/permissions/workflow" -f default_workflow_permissions=read -F can_approve_pull_request_reviews=false
if [ "$(gh api "repos/$R" --jq .private)" = true ]; then echo "later, when the repository is public: private reports, search for secrets, protection of main and tags, approval of releases and of strangers' builds"; exit $N; fi
api "private reports" -X PUT "repos/$R/private-vulnerability-reporting"
api "search for secrets, also before they are pushed" -X PATCH "repos/$R" -f 'security_and_analysis[secret_scanning][status]=enabled' -f 'security_and_analysis[secret_scanning_push_protection][status]=enabled'
api "builds for strangers only after a look" -X PUT "repos/$R/actions/permissions/fork-pr-contributor-approval" -f approval_policy=all_external_contributors
E=$(printf '{"wait_timer":0,"prevent_self_review":false,"reviewers":[{"type":"User","id":%s}],"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' "$(gh api "repos/$R" --jq .owner.id)" | gh api -X PUT "repos/$R/environments/release" --input - 2>&1 > /dev/null) && echo "ok: a release waits for the owner's approval" || { echo "NOT SET: approval of releases: $E"; N=1; }
P="repos/$R/environments/release/deployment-branch-policies"; [ -n "$(gh api "$P" --jq '.branch_policies[] | select(.name == "v*" and .type == "tag") | .id')" ] || api "only tags v* are released" -X POST "$P" -f 'name=v*' -f type=tag
rule() { name=$1 target=$2 ref=$3 rules=$4; id=$(gh api "repos/$R/rulesets" --jq ".[] | select(.name == \"$name\") | .id"); if [ -n "$id" ]; then m=PUT p=/$id; else m=POST p=; fi
  if E=$(printf '{"name":"%s","target":"%s","enforcement":"active","conditions":{"ref_name":{"include":["%s"],"exclude":[]}},"rules":[%s]}' "$name" "$target" "$ref" "$rules" | gh api -X $m "repos/$R/rulesets$p" --input - 2>&1 > /dev/null); then echo "ok: $name"; else echo "NOT SET: $name: $E"; N=1; fi; }
# into main only with a pull request whose checks have passed, for the owner too (15368: GitHub Actions)
C=; for c in "Rules of the repository" "App and tests" "code (c-cpp)" "code (actions)" dependencies; do C="$C${C:+,}{\"context\":\"$c\",\"integration_id\":15368}"; done
rule "main keeps its history" branch '~DEFAULT_BRANCH' '{"type":"deletion"},{"type":"non_fast_forward"},{"type":"pull_request","parameters":{"required_approving_review_count":0,"dismiss_stale_reviews_on_push":false,"require_code_owner_review":false,"require_last_push_approval":false,"required_review_thread_resolution":false,"allowed_merge_methods":["squash"]}},{"type":"required_status_checks","parameters":{"strict_required_status_checks_policy":false,"do_not_enforce_on_create":false,"required_status_checks":['"$C"']}}'
rule "releases stay what they are" tag 'refs/tags/v*' '{"type":"deletion"},{"type":"non_fast_forward"},{"type":"update"}'
exit $N
