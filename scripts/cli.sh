#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
if command -v openidea-plugin >/dev/null; then cd dist; exec openidea-plugin "$@"; fi
mkdir -p .work
if [[ ! -x .work/openidea-plugin ]]; then
  curl -fsSL https://github.com/l0ng-ai/openidea/releases/download/v0.1.58/openidea-plugin-linux-x86_64.gz -o .work/cli.gz
  echo "7704711a5a987826d83a5e98cd8799e801a37d0324142f4c2a8e05a2ae370d1e  .work/cli.gz" | shasum -a 256 -c -
  gunzip -c .work/cli.gz >.work/openidea-plugin
  chmod +x .work/openidea-plugin
fi
exec docker run --rm --network none --platform linux/amd64 -v "$PWD/.work/openidea-plugin:/cli:ro" -v "$PWD/dist:/dist" -w /dist python:3.10-slim-bookworm /cli "$@"
