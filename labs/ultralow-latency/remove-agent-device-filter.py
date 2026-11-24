#!/usr/bin/env python3
"""Remove only the OCI device filter of our privileged, disposable Agent container."""
import json
import subprocess
from pathlib import Path

container = json.loads(subprocess.check_output(['podman', 'inspect', 'dogbank-latency-datadog']))[0]
pid = container['State']['Pid']
identifier = container['Id']
path = next(line.split('::', 1)[1] for line in Path(f'/proc/{pid}/cgroup').read_text().splitlines() if '::' in line)
if identifier not in path:
    raise SystemExit('Refusing to change a cgroup not owned by the lab Agent.')
cgroup = '/sys/fs/cgroup' + path
programs = json.loads(subprocess.check_output(['bpftool', '-j', 'cgroup', 'show', cgroup]))
removed = []
for program in programs:
    if program['attach_type'] == 'cgroup_device':
        subprocess.run(['bpftool', 'cgroup', 'detach', cgroup, 'cgroup_device', 'id', str(program['id'])], check=True)
        removed.append(program['id'])
directory = Path('/var/lib/dogbank-lab/host-baseline')
directory.mkdir(parents=True, exist_ok=True)
(directory / 'agent-device-filter.json').write_text(json.dumps({'container': identifier, 'cgroup': cgroup, 'removed_program_ids': removed}))
