#!/usr/bin/env bash
# Read-only host inventory. Run outside the timed measurement, preferably as root.
set -u
if [[ "$(uname -s)" != Linux ]]; then echo 'Requires the EC2 Linux host.' >&2; exit 1; fi
section() { printf '\n### %s\n' "$1"; }
section kernel
uname -a
cat /etc/os-release /proc/cmdline
section cpu
lscpu
section kernel-config
pattern='^(# )?CONFIG_(BPF|BPF_SYSCALL|BPF_JIT|BPF_JIT_ALWAYS_ON|BPF_UNPRIV_DEFAULT_OFF|DEBUG_INFO_BTF|KPROBES|UPROBES|FTRACE|PERF_EVENTS|PREEMPT.*)(=| is not set)'
if [[ -r "/boot/config-$(uname -r)" ]]; then
  grep -E "$pattern" "/boot/config-$(uname -r)"
elif [[ -r /proc/config.gz ]]; then
  zcat /proc/config.gz | grep -E "$pattern"
else
  echo 'Kernel config unavailable; this does not mean eBPF is unsupported.'
fi
section policy
sysctl kernel.unprivileged_bpf_disabled kernel.perf_event_paranoid net.core.bpf_jit_enable 2>&1
section active-bpf
if command -v bpftool >/dev/null; then
  bpftool -j prog show
  bpftool -j link show
  bpftool -j net show
  bpftool -j cgroup tree /sys/fs/cgroup
  bpftool feature probe kernel
else
  echo 'bpftool missing: active programs were NOT verified.'
fi
section processes
ps -eo pid,psr,comm | grep -Ei 'datadog|system-probe|falco|cilium|java|postgres' || true
section containers
podman ps --format '{{.Names}} {{.Image}}' 2>&1
podman info --format '{{.Host.Security.Rootless}}' 2>&1
section clock-and-scheduler
cat /sys/devices/system/clocksource/clocksource0/current_clocksource 2>/dev/null
cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null
echo 'Inventory finished. Review errors/permissions before calling this a clean baseline.'
