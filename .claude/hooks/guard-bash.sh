#!/bin/bash
# PreToolUse (Bash): zatrzymuje typowe pomyłki, nie jest szczelną granicą bezpieczeństwa. Wymaga jq.
# Działa tylko w lokalnym Claude Code. Wątki projektu w chmurze nie uruchamiają hooków z repozytorium.
cmd=$(jq -er '.tool_input.command // ""') || { echo "Zablokowano: nie można odczytać wejścia hooka (czy jest jq?)" >&2; exit 2; }
block() { echo "Zablokowano: $1" >&2; exit 2; }
has() { grep -Eq -- "$1" <<<"$cmd"; }

git='(^|[;&|(])[[:space:]]*git([[:space:]]+-[cC][[:space:]]+[^[:space:]]+)*[[:space:]]+'
has "${git}push[^;&|]*[[:space:]](--force|-[a-z]*f[a-z]*([[:space:]]|\$)|\\+[^[:space:]])" && block "force push"
has "${git}add[[:space:]]([^;&|]*[[:space:]])?(-A|--all|\\./?)([[:space:]]|\$|[;&|])" && block "git add wszystkiego (dodawaj pliki jawnie)"
has '(^|[;&|(])[[:space:]]*(sudo[[:space:]]+)?(cat|head|tail|less|more|strings|xxd|od|base64|openssl|keytool|cp|mv|rm|sed|awk|tee|curl|git[[:space:]]+add)[[:space:]][^;&|]*(\.(jks|keystore|p12|pfx)([^[:alnum:]]|$)|keystore\.properties)' && block "dostęp do klucza podpisu"
has '(^|[;&|(])[[:space:]]*gh[[:space:]]+(secret|auth[[:space:]]+token)' && block "operacje na sekretach lub tokenach"
has '(^|[;&|(])[[:space:]]*(env|printenv|export[[:space:]]+-p)([[:space:]]*$|[[:space:]]*[;&|)]|[[:space:]]+[A-Z_]+[[:space:]]*$)|/proc/[^/[:space:]]+/environ' && block "wypisywanie zmiennych środowiskowych"
has '\$\{?(CLAUDE_CODE_OAUTH_TOKEN|GITHUB_TOKEN|GH_TOKEN|SIGNING_[A-Z0-9_]+)' && block "odczyt tokenów lub sekretów"
exit 0
