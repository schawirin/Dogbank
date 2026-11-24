#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -f .env ]]; then set -a; source .env; set +a; fi
PODMAN_BIN=${PODMAN_BIN:-"$PWD/podman.sh"}
if [[ -z ${PODMAN_COMPOSE_PROVIDER:-} && -x artifacts/tools/docker-compose ]]; then
  export PODMAN_COMPOSE_PROVIDER="$PWD/artifacts/tools/docker-compose"
fi
mode=${1:-control}
action=${2:-status}
export STUDY_MODE="$mode"
files=(-f compose.yaml)
case "$mode" in
  control) ;;
  agent|sdk|sdk-runtime|ebpf|async-metrics) files+=(-f compose.agent.yaml) ;;
  *) echo 'Modes: control, agent, sdk, sdk-runtime, ebpf, async-metrics' >&2; exit 1 ;;
esac
case "$mode" in
  sdk|sdk-runtime) files+=(-f compose.sdk.yaml) ;;
esac
[[ "$mode" != sdk-runtime ]] || files+=(-f compose.sdk-runtime.yaml)
[[ "$mode" != ebpf ]] || files+=(-f compose.ebpf.yaml)
[[ "$mode" != async-metrics ]] || files+=(-f compose.async-metrics.yaml)
compose() { "$PODMAN_BIN" compose -p dogbank-latency "${files[@]}" "$@"; }
case "$action" in
  config) compose config --quiet ;;
  build)
    for module in investment-module investment-registry-mock; do
      image=investment
      [[ "$module" != investment-registry-mock ]] || image=registry
      "$PODMAN_BIN" build --ignorefile Dockerfile.dockerignore -f Dockerfile \
        --build-arg "MODULE=$module" -t "localhost/dogbank-latency-$image:local" ../..
    done
    ;;
  up)
    if [[ "$mode" != control && "$(uname -s)" != Linux ]]; then
      echo 'Run instrumented scenarios on the EC2 Linux host.' >&2; exit 1
    fi
    if [[ "$mode" != control && $("$PODMAN_BIN" info --format '{{.Host.Security.Rootless}}') != false ]]; then
      echo 'Use rootful Podman for every EC2 measurement scenario, including control.' >&2; exit 1
    fi
    if [[ "$mode" == sdk* && ! -f artifacts/dd-java-agent.jar ]]; then
      echo 'Run ./prepare-sdk.sh first.' >&2; exit 1
    fi
    compose config --quiet
    # Remove the collector left by a previous scenario before starting this one.
    compose down --remove-orphans
    compose up -d --no-build
    echo 'Wait for /actuator/health and inspect telemetry before measuring.'
    ;;
  down) compose down --remove-orphans ;;
  reset)
    echo 'Removing only the dogbank-latency stack and its lab database.'
    compose down --remove-orphans --volumes
    ;;
  load)
    container_id=$(compose ps -q investment)
    [[ -n "$container_id" ]] || { echo 'Start the investment service first.' >&2; exit 1; }
    active_mode=$("$PODMAN_BIN" inspect --format '{{index .Config.Labels "org.dogbank.latency.mode"}}' "$container_id")
    [[ "$active_mode" == "$mode" ]] || { echo "Active mode is $active_mode, requested $mode" >&2; exit 1; }
    mkdir -p results
    run_id="${mode}-$(date -u +%Y%m%dT%H%M%SZ)-$$"
    {
      printf 'mode=%s\nrun_id=%s\n' "$mode" "$run_id"
      git rev-parse HEAD
      git status --short
      if command -v sha256sum >/dev/null; then digest=(sha256sum); else digest=(shasum -a 256); fi
      git diff HEAD | "${digest[@]}"
      "${digest[@]}" Dockerfile Dockerfile.dockerignore *.yaml *.xml *.js *.sh .env.example
      uname -a
      "$PODMAN_BIN" version
      # Image IDs include locally built images; never print resolved config (API key).
      "$PODMAN_BIN" image inspect localhost/dogbank-latency-investment:local localhost/dogbank-latency-registry:local \
        --format '{{.Id}} {{json .RepoDigests}}'
      compose images
      if [[ -f artifacts/dd-java-agent.sha256 ]]; then cat artifacts/dd-java-agent.{version,sha256}; fi
    } > "results/$run_id.manifest.txt" 2>&1
    # root maps to the invoking user in rootless Podman and can write the bind mount.
    compose run --rm --no-deps --user 0:0 \
      -v "$PWD/results:/results" -e RUN_ID="$run_id" -e STUDY_MODE="$mode" \
      load run --quiet /scripts/load.js
    ;;
  status) compose ps ;;
  *) echo 'Actions: config, build, up, down, reset, load, status' >&2; exit 1 ;;
esac
