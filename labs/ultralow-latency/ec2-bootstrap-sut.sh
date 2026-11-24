#!/usr/bin/env bash
set -euo pipefail
cd /opt/dogbank/labs/ultralow-latency
./prepare-sdk.sh
./lab.sh control build
podman pull docker.io/library/postgres:16.4
podman pull registry.datadoghq.com/agent:7.85.4
digest=$(podman image inspect registry.datadoghq.com/agent:7.85.4 --format '{{index .RepoDigests 0}}')
sed -i '/^DD_AGENT_IMAGE=/d' .env
printf 'DD_AGENT_IMAGE=%s\n' "$digest" >> .env
chmod 600 .env
./strict-host.sh control up
python3 - <<'PY'
import subprocess,json
programs=json.loads(subprocess.check_output(['bpftool','-j','prog','show']))
assert not programs, 'Control has loaded BPF programs'
print('Control validated: application ready, no Java agent, zero loaded BPF programs')
PY
