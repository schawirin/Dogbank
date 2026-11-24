#!/usr/bin/env bash
# Native Podman launch on EC2: no container cgroup device BPF and no bridge/proxy.
set -euo pipefail
cd "$(dirname "$0")"
[[ $(id -u) == 0 && $(uname -s) == Linux ]] || { echo 'Requires root on the dedicated Linux host.' >&2; exit 1; }
if [[ -f .env ]]; then set -a; source .env; set +a; fi
mode=${1:-control}
study=${LAB_STUDY_ID:-manual}
run=${LAB_RUN_ID:-manual}
[[ "$study" =~ ^[a-zA-Z0-9_-]+$ ]] || exit 2
[[ "$run" =~ ^[a-zA-Z0-9_-]+$ ]] || exit 2
action=${2:-status}
# Fixed control host refuses instrumentation, including manual shell/API mistakes.
if [[ -f /etc/dogbank-lab/role ]] && [[ $(cat /etc/dogbank-lab/role) == control && "$mode" != control ]]; then
  echo 'Host A is a fixed clean control; this mode is forbidden.' >&2
  exit 2
fi
case "$mode" in control|agent|sdk|sdk-runtime|ebpf|async-metrics|internal-timers) ;; *) exit 2;; esac
names=(dogbank-latency-investment dogbank-latency-registry dogbank-latency-postgres dogbank-latency-datadog)
common=(--detach --cgroups=disabled --network=host --security-opt label=disable)
case "$action" in
  down|reset)
    # Stop the application before the Agent so the tracer can flush on JVM shutdown.
    for name in "${names[@]}"; do
      if podman container exists "$name"; then
        podman stop --time 30 "$name" >/dev/null
        podman rm "$name" >/dev/null
      fi
    done
    if [[ "$action" == reset ]] && podman volume exists dogbank-latency-db; then podman volume rm dogbank-latency-db >/dev/null; fi
    ;;
  up)
    "$0" control reset
    if [[ "$mode" != control && "$mode" != internal-timers ]]; then
      : "${DD_API_KEY:?Datadog credentials required}"
      probe=false; [[ "$mode" != ebpf ]] || probe=true
      probe_options=()
      if [[ "$mode" == ebpf ]]; then
        probe_options=(-v /sys/kernel/debug:/sys/kernel/debug -v /lib/modules:/lib/modules:ro -v /usr/src:/usr/src:ro)
      fi
      # Agent privileges and cgroup/PID layout stay identical in every Agent-bearing
      # treatment. Remove its remaining OCI device filter using the scoped helper below.
      # Agent host tags use spaces and stay stable across rounds. Per-round tags
      # belong to runner samples and Java span attributes, avoiding stale host tags.
      podman run --detach --network=host --privileged "${probe_options[@]}" --name dogbank-latency-datadog \
        --pid=host --env DD_API_KEY --env DD_SITE \
        -e "DD_TAGS=project:dogbank-latency engine:exchange-core-0.5.3" -e DD_ENV=latency-lab -e "DD_HOSTNAME=${LAB_HOSTNAME:-dogbank-latency-sut}" \
        -e DD_APM_ENABLED=true -e DD_APM_NON_LOCAL_TRAFFIC=true -e DD_DOGSTATSD_NON_LOCAL_TRAFFIC=true \
        -e DD_LOGS_ENABLED=false -e DD_REMOTE_CONFIGURATION_ENABLED=false \
        -e DD_PROCESS_CONFIG_PROCESS_COLLECTION_ENABLED=false \
        -e "DD_SYSTEM_PROBE_ENABLED=$probe" -e "DD_SYSTEM_PROBE_SERVICE_MONITORING_ENABLED=$probe" \
        -e DD_SYSTEM_PROBE_PROCESS_SERVICE_INFERENCE_ENABLED=true \
        -e DD_RUNTIME_SECURITY_CONFIG_ENABLED=false -e DOCKER_HOST=unix:///run/podman/podman.sock \
        -v /run/podman/podman.sock:/run/podman/podman.sock:ro -v /proc:/host/proc:ro -v /sys/fs/cgroup:/host/sys/fs/cgroup:ro \
        "${DD_AGENT_IMAGE:?Pin DD_AGENT_IMAGE to a digest}" >/dev/null
      python3 ./remove-agent-device-filter.py
    fi
    podman volume create dogbank-latency-db >/dev/null
    podman run "${common[@]}" --name dogbank-latency-postgres \
      -e POSTGRES_DB=dogbank -e POSTGRES_USER=dogbank -e "POSTGRES_PASSWORD=${POSTGRES_PASSWORD:-dogbank-lab-only}" \
      -v dogbank-latency-db:/var/lib/postgresql/data docker.io/library/postgres:16.4 >/dev/null
    for attempt in {1..60}; do
      if podman exec dogbank-latency-postgres pg_isready -U dogbank -d dogbank >/dev/null 2>&1; then break; fi
      sleep 1
    done
    podman run "${common[@]}" --name dogbank-latency-registry \
      -e DD_SERVICE=dogbank-latency-registry -e DD_ENV=latency-lab \
      -e LOGGING_CONFIG=/config/log4j2-lab.xml -e LOGGING_LEVEL_ROOT=WARN \
      -e REGISTRY_SIMULATED_LATENCY_MS=0 -v "$PWD/log4j2-lab.xml:/config/log4j2-lab.xml:ro" \
      localhost/dogbank-latency-registry:local >/dev/null
    sdk_options=(); async=false; runtime=false; timings=false
    [[ "$mode" != async-metrics ]] || async=true
    [[ "$mode" != internal-timers ]] || timings=true
    [[ "$mode" != sdk-runtime ]] || runtime=true
    if [[ "$mode" == sdk || "$mode" == sdk-runtime ]]; then
      sdk_options=(-e JAVA_AGENT_OPT=-javaagent:/opt/datadog/dd-java-agent.jar -v "$PWD/artifacts/dd-java-agent.jar:/opt/datadog/dd-java-agent.jar:ro")
    fi
    podman run "${common[@]}" "${sdk_options[@]}" --name dogbank-latency-investment \
      -e "LAB_MODE=$mode" -e "LAB_METRICS_ASYNC_ENABLED=$async" \
      -e "LAB_INTERNAL_TIMINGS_ENABLED=$timings" -e "LAB_STUDY_ID=$study" -e "LAB_RUN_ID=$run" \
      -e SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5432/dogbank \
      -e SPRING_DATASOURCE_USERNAME=dogbank -e "SPRING_DATASOURCE_PASSWORD=${POSTGRES_PASSWORD:-dogbank-lab-only}" \
      -e INVESTMENT_REGISTRY_URL=http://127.0.0.1:8092 -e DD_AGENT_HOST=127.0.0.1 \
      -e DD_SERVICE=dogbank-latency-investment -e DD_ENV=latency-lab -e DD_VERSION=exchange-core-0.5.3 \
      -e "DD_TAGS=scenario:$mode,study_id:$study,engine:exchange-core-0.5.3" \
      -e DD_TRACE_ENABLED=true -e DD_TRACE_SAMPLE_RATE=1 -e DD_TRACE_RATE_LIMIT=100000 -e DD_PROFILING_ENABLED=false \
      -e "DD_RUNTIME_METRICS_ENABLED=$runtime" -e "DD_JMXFETCH_ENABLED=$runtime" \
      -e DD_LOGS_INJECTION=false -e DD_APPSEC_ENABLED=false -e DD_IAST_ENABLED=false \
      -e DD_DATA_STREAMS_ENABLED=false -e DD_DYNAMIC_INSTRUMENTATION_ENABLED=false -e DD_REMOTE_CONFIG_ENABLED=false \
      -e LOGGING_CONFIG=/config/log4j2-lab.xml -e LOGGING_LEVEL_ROOT=WARN \
      -v "$PWD/log4j2-lab.xml:/config/log4j2-lab.xml:ro" localhost/dogbank-latency-investment:local >/dev/null
    ready=false
    for attempt in {1..90}; do
      if curl -fsS http://127.0.0.1:8091/actuator/health >/dev/null 2>&1; then ready=true; break; fi
      sleep 1
    done
    [[ "$ready" == true ]] || { podman logs --tail 30 dogbank-latency-investment >&2; exit 1; }
    curl -fsS http://127.0.0.1:8091/api/latency/status
    ;;
  status)
    podman ps --format '{{.Names}} {{.Status}}'
    bpftool -j prog show
    ;;
  *) exit 2 ;;
esac
