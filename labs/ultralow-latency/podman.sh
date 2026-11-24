#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if command -v podman >/dev/null; then exec podman "$@"; fi
if [[ -x artifacts/tools/podman/bin/podman ]]; then
  export CONTAINERS_CONF="$PWD/artifacts/tools/containers.conf"
  exec "$PWD/artifacts/tools/podman/bin/podman" "$@"
fi
echo 'Install the Podman CLI or set PODMAN_BIN when calling lab.sh.' >&2
exit 1
