#!/bin/bash
# Run the publisher argument sequence with an explicit configuration outside the source.
# Compare the fixture with recorded Ruby output using the normalized DOM.
# usage: scripts/e2e.sh [dir-containing-jekyll-shim]   (default: jekyll/, i.e. jekyll/target/jekyll.jar)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BIN="$(cd "${1:-$ROOT/jekyll}" && pwd)"
TEMP_ROOT="$(mktemp -d)"
OUT="$TEMP_ROOT/site-out"
CONFIG="$TEMP_ROOT/publisher config.yml"
cd "$ROOT/jekyll/tests/e2e/site"
cp _config.yml "$CONFIG"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    cmd //c "$(cygpath -w "$BIN/jekyll-shim.cmd")" build --safe --source "$(cygpath -w "$PWD")" \
      --config "$(cygpath -w "$CONFIG")" --destination "$(cygpath -w "$OUT")" ;;
  *) "$BIN/jekyll-shim" build --safe --source "$PWD" --config "$CONFIG" --destination "$OUT" ;;
esac
PY=python3; command -v python3 >/dev/null 2>&1 || PY=python
"$PY" -I "$ROOT/scripts/domdiff.py" "$ROOT/jekyll/tests/e2e/expected" "$OUT"
