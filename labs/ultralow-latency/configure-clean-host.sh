#!/usr/bin/env bash
# Dedicated, disposable benchmark hosts ONLY. Keep this policy identical in every treatment.
set -euo pipefail
[[ $(id -u) == 0 && ${1:-} == --apply ]] || { echo 'Run as root with --apply on the dedicated lab host.' >&2; exit 1; }
mkdir -p /var/lib/dogbank-lab/host-baseline
bpftool -j prog show > /var/lib/dogbank-lab/host-baseline/before-programs.json
bpftool -j cgroup tree /sys/fs/cgroup > /var/lib/dogbank-lab/host-baseline/before-cgroups.json
# Exact owners observed on this AMI, including fwupd activated later by a timer.
for unit in systemd-networkd systemd-udevd polkit systemd-journald chrony systemd-resolved systemd-logind fwupd systemd-timedated packagekit; do
  mkdir -p "/etc/systemd/system/$unit.service.d"
  cat > "/etc/systemd/system/$unit.service.d/99-dogbank-lab-no-bpf.conf" <<'EOF'
[Service]
IPAddressAllow=
IPAddressDeny=
IPAccounting=no
SocketBindAllow=
SocketBindDeny=
RestrictNetworkInterfaces=
BPFProgram=
PrivateDevices=no
DeviceAllow=
DevicePolicy=auto
EOF
done
systemctl daemon-reload
echo 'Lab-only service policies applied. Reboot, then require bpftool prog show to be empty.'
