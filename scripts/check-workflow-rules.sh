#!/usr/bin/env bash
# Fails if a workflow does anything but build, test and package this project. GitHub Actions
# may not be used as general computing or to work on other sites, and a malware research project
# is one step from both: analysing samples on a runner. So no workflow may
#   - run on a schedule (a workflow here runs because the code changed, or a person started it),
#   - fetch, name or analyse malware samples (the real-sample tests run on a researcher's own
#     machine; see docs/TESTING.md), or
#   - contact a host that is not on the short list below. Hosts that actions and build tools
#     reach by themselves (package registries) do not appear in the workflow text and are not
#     judged here.
# CI runs this; CONTRIBUTING.md has the rule in words.
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
shopt -s nullglob
workflows=("${@:-}")
if [[ -z "${workflows[0]}" ]]; then
    workflows=("$repo"/.github/workflows/*.yml "$repo"/.github/workflows/*.yaml)
fi

# Hosts a workflow may name: this platform, and the one download no package manager covers.
allowed_hosts='github\.com|api\.nuget\.org'

failed=0
report() {
    echo "error: $1" >&2
    echo "$2" >&2
    failed=1
}

# Comment lines explain; they do nothing.
code() { grep -HnvE "^[[:space:]]*#" "${workflows[@]}" || true; }

scheduled="$(code | grep -E "^[^:]+:[0-9]+:[[:space:]]*(-[[:space:]]+)?[\"']?(schedule|cron)[\"']?[[:space:]]*:" || true)"
[[ -z "$scheduled" ]] || report "a workflow runs on a schedule:" "$scheduled"

samples="$(code | grep -iE "fetch-sample|MB_AUTH_KEY|JAVABYTE_SAMPLES|bazaar|abuse\.ch|virustotal|malshare|vx-underground|urlhaus|threatfox|hybrid-analysis|any\.run" || true)"
[[ -z "$samples" ]] || report "a workflow refers to malware samples or a sample source:" "$samples"

hosts="$(code | grep -E "[a-z][a-z0-9+.-]*://" | grep -vE "[a-z][a-z0-9+.-]*://($allowed_hosts)([/:\"' ]|$)" || true)"
[[ -z "$hosts" ]] || report "a workflow names a host that is not on the list in $(basename "$0"):" "$hosts"

if [[ $failed -ne 0 ]]; then
    exit 1
fi
echo "Workflows only build, test and package this project."
