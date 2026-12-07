#!/usr/bin/env bash
# The pipeline's acceptance-test targets: put a repository back in its baseline state, or make a new one in
# that state. See README.md next to this script.
#
#   test-target.sh reset  [OWNER/REPO] [--target NAME] [--dry-run]   default cpage-pivotal/santas-workshop
#   test-target.sh mirror OWNER/REPO [--target NAME] [--private]
#
# A target is a directory here: santas-workshop (Spring) or santas-workshop-ng (Angular). Which one a
# repository gets follows from its baseline tag, its name or --target.
#
# A target holds baseline.bundle (one commit, tag `baseline`) and the issues in issues/*.md, so neither
# command needs the original repository. Needs gh (signed in, with rights to push and to manage issues) and git.
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
DEFAULT_REPO=cpage-pivotal/santas-workshop
DRY=0
TARGET=""
BUNDLE=""
ISSUES=""

usage() { sed -n '2,/^set -euo/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//'; exit 2; }
die() { echo "✗ $*" >&2; exit 1; }
say() { echo "• $*"; }
run() { if ((DRY)); then echo "  (dry run) $*"; else "$@"; fi; }

targets() { local d; for d in "$HERE"/*/; do [[ -f "$d/baseline.bundle" ]] && basename "$d"; done; }
is_target() { [[ -n "$1" && "$1" != */* && -f "$HERE/$1/baseline.bundle" ]]; }

# A temporary repository holding a bundle's baseline commit; prints its directory
baseline_repo() {
  local dir; dir=$(mktemp -d)
  git -C "$dir" init -q
  git -C "$dir" fetch -q "$1" 'refs/tags/baseline:refs/tags/baseline'
  echo "$dir"
}

# Sets TARGET, BUNDLE and ISSUES for a repository. A reset force-pushes, so a repository whose baseline tag,
# name or --target point at different targets is refused, as is one that none of them identifies.
use_target() {
  local repo=$1 wanted=$2 named="" tagged="" sha t dir
  [[ -z "$wanted" ]] || is_target "$wanted" || die "no target '$wanted'; there are: $(targets | xargs)"
  is_target "${repo#*/}" && named=${repo#*/}
  sha=$(gh api "repos/$repo/commits/baseline" --jq .sha 2>/dev/null) || sha=""
  if [[ -n "$sha" ]]; then
    for t in $(targets); do
      dir=$(baseline_repo "$HERE/$t/baseline.bundle")
      [[ "$(git -C "$dir" rev-parse 'baseline^{commit}')" == "$sha" ]] && tagged=$t
      rm -rf "$dir"
    done
  fi
  TARGET=${tagged:-${wanted:-$named}}
  [[ -n "$TARGET" ]] || die "can't tell which target $repo is; pass --target ($(targets | xargs))"
  for t in "$wanted" "$named"; do
    [[ -z "$t" || "$t" == "$TARGET" ]] || die "$repo looks like $TARGET and also like $t; not touching it"
  done
  BUNDLE="$HERE/$TARGET/baseline.bundle"
  ISSUES="$HERE/$TARGET/issues"
}

field() { awk -v k="$1" 'NR>1 && /^---$/{exit} $0 ~ "^"k": "{sub("^"k": ",""); print; exit}' "$2"; }
body() { awk 'n>=2{print} /^---$/{n++}' "$1"; }

ensure_labels() {
  local repo=$1
  run gh label create bug --color d73a4a --description "Something isn't working" -R "$repo" --force >/dev/null
  run gh label create enhancement --color a2eeef --description "New feature or request" -R "$repo" --force >/dev/null
  run gh label create small --color c2e0c6 --description "A short change" -R "$repo" --force >/dev/null
  run gh label create medium --color fbca04 --description "A change across a few files" -R "$repo" --force >/dev/null
  run gh label create large --color d93f0b --description "A change across features" -R "$repo" --force >/dev/null
}

push_baseline() {
  local repo=$1 dir sha current
  dir=$(baseline_repo "$BUNDLE")
  sha=$(git -C "$dir" rev-parse 'baseline^{commit}')
  current=$(gh api "repos/$repo/commits/main" --jq .sha 2>/dev/null) || current=""
  if [[ "$current" == "$sha" ]]; then
    say "main is already the baseline (${sha:0:7})"
  else
    say "main: ${current:0:7}${current:+ }→ baseline ${sha:0:7} (force push)"
    run git -C "$dir" push -q --force "https://github.com/$repo.git" "$sha:refs/heads/main"
  fi
  run git -C "$dir" push -q --force "https://github.com/$repo.git" refs/tags/baseline
  rm -rf "$dir"
}

# Every issue in issues/*.md, open and as written: found by its title (reopened and rewritten if it changed), else created
sync_issues() {
  local repo=$1 existing f title labels number state current tmp
  existing=$(gh issue list -R "$repo" --state all --limit 500 --json number,title,state,labels \
    --jq '.[] | [.number, .state, .title, ([.labels[].name] | join(","))] | @tsv')
  tmp=$(mktemp)
  for f in "$ISSUES"/*.md; do
    title=$(field title "$f"); labels=$(field labels "$f")
    body "$f" > "$tmp"
    read -r number state current < <(awk -F'\t' -v t="$title" '$3==t{print $1, $2, $4; exit}' <<<"$existing") || true
    if [[ -z "${number:-}" ]]; then
      say "create: $title"
      run gh issue create -R "$repo" --title "$title" --body-file "$tmp" --label "$labels" >/dev/null
    else
      [[ "$state" == CLOSED ]] && { say "reopen #$number: $title"; run gh issue reopen "$number" -R "$repo" >/dev/null; }
      local args=(--body-file "$tmp" --add-label "$labels") extra
      for extra in ${current//,/ }; do [[ ",$labels," == *",$extra,"* ]] || args+=(--remove-label "$extra"); done
      say "restore #$number: $title"
      run gh issue edit "$number" -R "$repo" "${args[@]}" >/dev/null
    fi
    number=""
  done
  rm -f "$tmp"
  # Issues opened since (by hand, or a test's free-text ticket) are left alone, but listed
  local known; known=$(for f in "$ISSUES"/*.md; do field title "$f"; done)
  awk -F'\t' '$2=="OPEN"{print $1"\t"$3}' <<<"$existing" | while IFS=$'\t' read -r n t; do
    grep -qxF "$t" <<<"$known" || say "left open, not in the baseline: #$n $t"
  done
}

reset() {
  local repo=$1 pr ref
  gh repo view "$repo" --json name >/dev/null
  use_target "$repo" "$2"
  say "resetting $repo to the $TARGET baseline"
  # The pipeline's pull requests and branches: sdlc/<runId>
  for pr in $(gh pr list -R "$repo" --state open --limit 200 --json number,headRefName \
      --jq '.[] | select(.headRefName | startswith("sdlc/")) | .number'); do
    say "close PR #$pr"
    run gh pr close "$pr" -R "$repo" --comment "Closed: the repository was reset to its baseline." >/dev/null
  done
  for ref in $(gh api --paginate "repos/$repo/git/matching-refs/heads/sdlc/" --jq '.[].ref'); do
    say "delete branch ${ref#refs/heads/}"
    run gh api -X DELETE "repos/$repo/git/${ref}" >/dev/null
  done
  push_baseline "$repo"
  ensure_labels "$repo"
  sync_issues "$repo"
  dev_apps "$repo"
}

mirror() {
  local repo=$1 visibility=$2
  use_target "$repo" "$3"
  say "creating $repo ($visibility) from $TARGET"
  gh repo create "$repo" "--$visibility" --description "$(cat "$HERE/$TARGET/description")" >/dev/null
  push_baseline "$repo"
  ensure_labels "$repo"
  sync_issues "$repo"
  say "done: https://github.com/$repo"
}

# Dev deployments the pipeline left behind (its cleanup deletes them; a failed run may not)
dev_apps() {
  command -v cf >/dev/null || return 0
  local name=${1#*/}
  cf apps 2>/dev/null | awk -v p="dev-$name-" 'index($1, p)==1 {print $1}' | while read -r app; do
    say "dev app still deployed (not deleted): $app  → cf delete $app -r -f"
  done
}

[[ $# -ge 1 ]] || usage
cmd=$1; shift
[[ "$cmd" == reset || "$cmd" == mirror ]] || usage
repo=""; target=""; visibility=public
while (($#)); do
  case "$1" in
    --target) [[ $# -ge 2 ]] || usage; target=$2; shift ;;
    --dry-run) [[ "$cmd" == reset ]] || usage; DRY=1 ;;
    --private) [[ "$cmd" == mirror ]] || usage; visibility=private ;;
    -*) usage ;;
    *) repo=$1 ;;
  esac
  shift
done
if [[ "$cmd" == reset ]]; then
  reset "${repo:-$DEFAULT_REPO}" "$target"
else
  [[ -n "$repo" ]] || usage
  mirror "$repo" "$visibility" "$target"
fi
