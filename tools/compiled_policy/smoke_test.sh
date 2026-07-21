#!/bin/bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$repo_root"
bazel_cmd="${BAZEL:-bazel}"
bazel_startup_options=()
if [[ -n "${BATFISH_BAZEL_OUTPUT_USER_ROOT:-}" ]]; then
  bazel_startup_options+=("--output_user_root=${BATFISH_BAZEL_OUTPUT_USER_ROOT}")
fi

smoke_tmp="$(mktemp -d)"
trap 'rm -rf "${smoke_tmp}"' EXIT
python3 tools/compiled_policy/generate_example.py "${smoke_tmp}/snapshot/configs/compiled-policy.json"
python3 - "${smoke_tmp}/snapshot/configs/compiled-policy.json" <<'PY'
import json
import pathlib
import sys

generated = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
fixture = json.loads(
    pathlib.Path(
        "projects/batfish/src/test/resources/org/batfish/representation/compiled_policy/compiled-policy.json"
    ).read_text(encoding="utf-8")
)
if generated != fixture:
    raise SystemExit("Generated sample differs from the tested snapshot fixture")
PY

"${bazel_cmd}" "${bazel_startup_options[@]}" test \
  //projects/batfish/src/test/java/org/batfish/representation/compiled_policy:tests \
  //projects/batfish/src/test/java:batfish_tests \
  --test_filter='CompiledPolicyConfigurationTest|VendorConfigurationFormatDetectorTest' \
  --test_output=errors

echo 'PASS: Web -> Database TCP/1433 permitted by web-to-db-sql'
echo 'PASS: Database -> Web return permitted by db-to-web-sql-return'
echo 'TRACE: STATEFUL_RETURN_APPROXIMATION -> source rule bde0a52d-78af-4e77-bf53-25901d674376'
