#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
STAGING_ROOT="${1:-${STAGING_DIR:-}}"

if [[ -z "$STAGING_ROOT" ]]; then
  printf 'Usage: %s /path/to/noasaba_test_server\n' "$0" >&2
  printf '   or: STAGING_DIR=/path/to/noasaba_test_server %s\n' "$0" >&2
  exit 2
fi
STAGING_ROOT="$(cd -- "$STAGING_ROOT" && pwd)"

PAPER_API_JAR="${PAPER_API_JAR:-$STAGING_ROOT/versions/26.2/paper-26.2.jar}"
VOTING_PLUGIN_JAR="${VOTING_PLUGIN_JAR:-}"
LUCKPERMS_PLUGIN_JAR="${LUCKPERMS_PLUGIN_JAR:-}"
SUBSCRIPTION_JAR="${SUBSCRIPTION_JAR:-}"

require_file() {
  if [[ ! -f "$1" ]]; then
    printf 'Required STAGING artifact is missing: %s\n' "$1" >&2
    exit 2
  fi
}

resolve_one() {
  local explicit="$1"
  local pattern="$2"
  local label="$3"
  if [[ -n "$explicit" ]]; then
    require_file "$explicit"
    printf '%s\n' "$explicit"
    return
  fi
  local -a matches=()
  shopt -s nullglob
  matches=("$STAGING_ROOT"/$pattern)
  shopt -u nullglob
  if (( ${#matches[@]} != 1 )); then
    printf 'Expected exactly one %s matching %s, found %s\n' "$label" "$pattern" "${#matches[@]}" >&2
    exit 2
  fi
  printf '%s\n' "${matches[0]}"
}

require_file "$PAPER_API_JAR"
SUBSCRIPTION_JAR="$(resolve_one "$SUBSCRIPTION_JAR" 'plugins/noasaba_subscription-*.jar' 'subscription plugin jar')"
VOTING_PLUGIN_JAR="$(resolve_one "$VOTING_PLUGIN_JAR" 'plugins/VotingPlugin-*.jar' 'VotingPlugin jar')"
LUCKPERMS_PLUGIN_JAR="$(resolve_one "$LUCKPERMS_PLUGIN_JAR" 'plugins/LuckPerms-*.jar' 'LuckPerms jar')"
if [[ ! -d "$STAGING_ROOT/libraries" ]]; then
  printf 'Required STAGING libraries directory is missing: %s\n' "$STAGING_ROOT/libraries" >&2
  exit 2
fi

for command in javac jar find sort; do
  command -v "$command" >/dev/null || { printf 'Required command not found: %s\n' "$command" >&2; exit 2; }
done

if ! jar tf "$PAPER_API_JAR" | grep -q '^net/minecraft/commands/arguments/item/ItemArgument.class$'; then
  printf 'Paper 26.2 runtime jar lacks the expected vanilla ItemArgument class: %s\n' "$PAPER_API_JAR" >&2
  exit 2
fi
if ! jar tf "$SUBSCRIPTION_JAR" | grep -q '^com/noasaba/subscription/SubscriptionPlugin.class$'; then
  printf 'Subscription jar lacks the expected plugin API class: %s\n' "$SUBSCRIPTION_JAR" >&2
  exit 2
fi
if ! jar tf "$VOTING_PLUGIN_JAR" | grep -q '^com/bencodez/votingplugin/VotingPluginHooks.class$'; then
  printf 'VotingPlugin jar lacks the expected API entry point: %s\n' "$VOTING_PLUGIN_JAR" >&2
  exit 2
fi

CLASSPATH="$PAPER_API_JAR:$SUBSCRIPTION_JAR:$VOTING_PLUGIN_JAR:$LUCKPERMS_PLUGIN_JAR"
while IFS= read -r -d '' dependency; do
  CLASSPATH="$CLASSPATH:$dependency"
done < <(find "$STAGING_ROOT/libraries" -type f -name '*.jar' -print0 | sort -z)

OUTPUT_DIR="$SCRIPT_DIR/build"
CLASSES_DIR="$OUTPUT_DIR/classes"
rm -rf -- "$CLASSES_DIR"
mkdir -p -- "$CLASSES_DIR"

javac --release 25 -encoding UTF-8 -classpath "$CLASSPATH" -d "$CLASSES_DIR" \
  "$SCRIPT_DIR/src/com/noasaba/e2e/CommandPotionE2E.java"
cp -- "$SCRIPT_DIR/resources/plugin.yml" "$CLASSES_DIR/plugin.yml"
cp -- "$SCRIPT_DIR/resources/config.yml" "$CLASSES_DIR/config.yml"
jar --create --file "$OUTPUT_DIR/CommandPotionE2E.jar" -C "$CLASSES_DIR" .

printf 'Built test-only helper: %s\n' "$OUTPUT_DIR/CommandPotionE2E.jar"
printf 'Compiled against Paper runtime: %s\n' "$PAPER_API_JAR"
printf 'Compiled against subscription plugin: %s\n' "$SUBSCRIPTION_JAR"
printf 'Compiled against VotingPlugin: %s\n' "$VOTING_PLUGIN_JAR"
printf 'Compiled against LuckPerms: %s\n' "$LUCKPERMS_PLUGIN_JAR"
printf 'No server was started and no STAGING files were changed.\n'
