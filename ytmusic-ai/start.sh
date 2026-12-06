#!/usr/bin/env bash
# Mac / Linux: ./start.sh   (휴대폰에서도 열려면 ./start.sh --lan)
set -e
cd "$(dirname "$0")"
[ -x .venv/bin/python ] || python3 -m venv .venv
.venv/bin/python -m pip install -q -U --disable-pip-version-check -r requirements.txt
exec .venv/bin/python ytm_ai.py "$@"
