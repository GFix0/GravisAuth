#!/bin/bash
# Run the control-plane unit tests from any checkout.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"
PYTHONPATH=. python3 -m unittest discover -s tests -v "$@"
