#!/usr/bin/env bash
# =============================================================================
# API Gateway performance-testing environment orchestrator.
# See performance/README.md for the full workflow. All commands run against
# the INDEPENDENT compose project (atm-gateway-perf); the root compose stack
# is never touched.
#
# Usage: ./run.sh <command> [args]
#   build                 Build the upstream-simulator image
#   up                    Start gateway+simulator+prometheus+grafana, wait healthy
#   down [--volumes]      Stop the stack (pass --volumes to drop data)
#   profile A|B|C|D       Write profile limits into .env (then: up -d --force-recreate gateway)
#   k6 <scenario> [--external]
#                         Run a k6 scenario; results go to results/<ts>-<scenario>-<sha>/
#   manifest [dir]        Write/refresh manifest.json for a results dir (default: newest)
#   stats                 Pretty-print simulator latency/error stats
#   check                 Verify stack health, actuator, Prometheus targets, metrics
#   logs [service]        Follow compose logs
#   ps                    Compose ps
#   config                Validate/preview the effective compose config
#
# Scenarios: smoke, baseline, ramp-up, sustained, spike, stress
# (stress REQUIRES explicit owner authorization - see README).
# =============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

COMPOSE=(docker compose -f compose.yaml)
GATEWAY_CONTAINER="atm-gateway-perf"
SIM_CONTAINER="atm-perf-simulator"
SIM_HOST="http://127.0.0.1:${SIM_HOST_PORT:-8081}"
GATEWAY_HOST="https://127.0.0.1:${ATM_HTTPS_PORT:-8443}"

die() { echo "error: $*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1 || die "required command not found: $1"; }

json() { # jq if available, else python fallback
  if command -v jq >/dev/null 2>&1; then jq "$@"; else python3 -m json.tool; fi
}

image_id() { docker image inspect --format '{{.Id}}' "$1" 2>/dev/null || echo "missing"; }

git_sha() { git -C "$SCRIPT_DIR" rev-parse --short HEAD 2>/dev/null || echo "nogit"; }
git_branch() { git -C "$SCRIPT_DIR" rev-parse --abbrev-ref HEAD 2>/dev/null || echo "nogit"; }
git_dirty() { [ -n "$(git -C "$SCRIPT_DIR" status --porcelain 2>/dev/null)" ] && echo true || echo false; }

# --- .env helpers -------------------------------------------------------------
set_env() { # set_env KEY VALUE  (in-place in .env)
  local key="$1" val="$2"
  touch .env
  if grep -q "^${key}=" .env; then
    sed -i "s|^${key}=.*|${key}=${val}|" .env
  else
    printf '%s=%s\n' "$key" "$val" >> .env
  fi
}

# --- commands ------------------------------------------------------------------
cmd_build() {
  "${COMPOSE[@]}" build upstream-simulator
}

cmd_up() {
  "${COMPOSE[@]}" up -d
  echo "Waiting for gateway to become healthy (image HEALTHCHECK: actuator/health)..."
  local i status
  for i in $(seq 1 60); do
    status="$(docker inspect -f '{{.State.Health.Status}}' "$GATEWAY_CONTAINER" 2>/dev/null || echo starting)"
    if [ "$status" = "healthy" ]; then
      echo "gateway healthy after ~$((i * 2))s"
      echo "gateway: $GATEWAY_HOST | prometheus: http://127.0.0.1:${PROM_HOST_PORT:-9090} | grafana: http://127.0.0.1:${GRAFANA_HOST_PORT:-3000} (admin/admin)"
      return 0
    fi
    sleep 2
  done
  echo "gateway not healthy after 120s. Diagnose with: $0 logs gateway" >&2
  return 1
}

cmd_down() {
  "${COMPOSE[@]}" down "$@"
}

cmd_profile() {
  local p="${1:-}" mem cpus res
  case "$p" in
    A) mem=2g; cpus=2; res=1g ;;
    B) mem=4g; cpus=2; res=2g ;;
    C) mem=8g; cpus=2; res=4g ;;
    D) mem=8g; cpus=4; res=4g ;;
    *) die "usage: $0 profile A|B|C|D  (heap = 50% of memory via MaxRAMPercentage)" ;;
  esac
  set_env PROFILE_MEMORY "$mem"
  set_env PROFILE_CPUS "$cpus"
  set_env PROFILE_MEMORY_RESERVATION "$res"
  set_env PROFILE_HEAP_PERCENT "50.0"
  echo "Profile $p written to .env: memory=$mem cpus=$cpus heap=50% ($res reserved)"
  echo "Apply with: ${COMPOSE[*]} up -d --force-recreate gateway"
}

write_manifest() { # write_manifest <dir>
  local dir="$1"
  need docker
  mkdir -p "$dir"
  local gateway_img="${ATM_GATEWAY_IMAGE:-atm-gateway:25}"
  local k6_img="${K6_IMAGE:-grafana/k6:latest}"
  local prom_img="${PROMETHEUS_IMAGE:-prom/prometheus:latest}"
  local grafana_img="${GRAFANA_IMAGE:-grafana/grafana:latest}"
  local k6_version
  k6_version="$(docker run --rm --entrypoint k6 "$k6_img" version -q 2>/dev/null || echo unknown)"
  local prom_version
  prom_version="$(docker run --rm --entrypoint /bin/prometheus "$prom_img" --version 2>/dev/null | head -1 | awk '{print $3}' || echo unknown)"

  if command -v jq >/dev/null 2>&1; then
    jq -n \
      --arg ts "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
      --arg sha "$(git_sha)" --arg branch "$(git_branch)" --arg dirty "$(git_dirty)" \
      --arg gwImg "$gateway_img" --arg gwId "$(image_id "$gateway_img")" \
      --arg simId "$(image_id atm-perf-upstream-simulator:local)" \
      --arg k6Img "$k6_img" --arg k6Id "$(image_id "$k6_img")" --arg k6Ver "$k6_version" \
      --arg promImg "$prom_img" --arg promId "$(image_id "$prom_img")" --arg promVer "$prom_version" \
      --arg grafanaImg "$grafana_img" --arg grafanaId "$(image_id "$grafana_img")" \
      --arg mem "${PROFILE_MEMORY:-2g}" --arg cpus "${PROFILE_CPUS:-2}" \
      --arg heapPct "${PROFILE_HEAP_PERCENT:-50.0}" --arg res "${PROFILE_MEMORY_RESERVATION:-1g}" \
      --arg pool "${ATM_POOL_MAX_CONNECTIONS:-4000}" \
      --arg simLatency "${SIM_BASE_LATENCY_MS:-10}" --arg simJitter "${SIM_LATENCY_JITTER_MS:-0}" \
      --arg simSeed "${SIM_SEED:-42}" --arg simDet "${SIM_DETERMINISTIC:-false}" \
      --arg simPayload "${SIM_PAYLOAD_BYTES:-1024}" --arg simErr "${SIM_ERROR_RATE:-0}" \
      --arg k6Route "${K6_ROUTE:-/webatm/post-service}" --arg k6Method "${K6_METHOD:-POST}" \
      --arg k6Rate "${K6_RATE:-}" --arg k6Duration "${K6_DURATION:-}" --arg k6Vus "${K6_VUS:-}" \
      --arg cpusHost "$(nproc)" \
      --arg memHost "$(awk '/MemTotal/ {print $2" kB"}' /proc/meminfo)" \
      --arg dockerVer "$(docker version --format '{{.Server.Version}}' 2>/dev/null || echo unknown)" \
      '{
        timestamp: $ts,
        git: { sha: $sha, branch: $branch, dirty: ($dirty == "true") },
        images: {
          gateway: { ref: $gwImg, id: $gwId },
          simulator: { ref: "atm-perf-upstream-simulator:local", id: $simId },
          k6: { ref: $k6Img, id: $k6Id, version: $k6Ver },
          prometheus: { ref: $promImg, id: $promId, version: $promVer },
          grafana: { ref: $grafanaImg, id: $grafanaId }
        },
        profile: { memory: $mem, cpus: ($cpus | tonumber), heapPercent: ($heapPct | tonumber), reservation: $res },
        pool: { maxConnections: ($pool | tonumber) },
        simulator: {
          baseLatencyMs: ($simLatency | tonumber), latencyJitterMs: ($simJitter | tonumber),
          seed: ($simSeed | tonumber), deterministic: ($simDet == "true"),
          payloadBytes: ($simPayload | tonumber), errorRate: ($simErr | tonumber)
        },
        k6: { route: $k6Route, method: $k6Method, rate: $k6Rate, duration: $k6Duration, vus: $k6Vus },
        host: { cpus: ($cpusHost | tonumber), memTotal: $memHost, dockerVersion: $dockerVer }
      }' > "$dir/manifest.json"
  else
    # Fallback without jq: minimal manifest via printf.
    {
      printf '{\n'
      printf '  "timestamp": "%s",\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
      printf '  "git": { "sha": "%s", "branch": "%s", "dirty": %s },\n' "$(git_sha)" "$(git_branch)" "$(git_dirty)"
      printf '  "images": { "gateway": { "ref": "%s", "id": "%s" }, "simulator": { "id": "%s" } },\n' \
        "$gateway_img" "$(image_id "$gateway_img")" "$(image_id atm-perf-upstream-simulator:local)"
      printf '  "profile": { "memory": "%s", "cpus": %s },\n' "${PROFILE_MEMORY:-2g}" "${PROFILE_CPUS:-2}"
      printf '  "host": { "cpus": %s, "memTotal": "%s" }\n' "$(nproc)" "$(awk '/MemTotal/ {print $2" kB"}' /proc/meminfo)"
      printf '}\n'
    } > "$dir/manifest.json"
  fi
  echo "manifest written: $dir/manifest.json"
}

cmd_manifest() {
  local dir="${1:-}"
  if [ -z "$dir" ]; then
    dir="$(ls -1d results/*/ 2>/dev/null | sort | tail -1 || true)"
    [ -n "$dir" ] || die "no results dir found; pass one explicitly"
    dir="${dir%/}"
  fi
  write_manifest "$dir"
}

cmd_k6() {
  local scenario="${1:-smoke}"
  shift || true
  local mode="container"
  while [ $# -gt 0 ]; do
    case "$1" in
      --external) mode="external" ;;
      *) die "unknown k6 option: $1 (supported: --external)" ;;
    esac
    shift
  done

  local script="scripts/${scenario}.js"
  [ -f "k6/$script" ] || die "unknown scenario '$scenario' (available: smoke, baseline, ramp-up, sustained, spike, stress)"
  [ "$scenario" = "stress" ] && echo "WARNING: stress scenario - ensure owner authorization before running." >&2

  local ts sha rel dir
  ts="$(date -u +%Y%m%dT%H%M%SZ)"
  sha="$(git_sha)"
  rel="${ts}-${scenario}-${sha}"
  dir="results/$rel"
  mkdir -p "$dir"

  # TLS: the gateway serves the image's bundled self-signed TEST keystore, so
  # verification is skipped via the CLI flag (reliable across k6 versions; the
  # per-request param alone is ignored by k6 v2.x). -u keeps result files
  # owned by the invoking user (the k6 image runs as uid 12345 by default).
  if [ "$mode" = "container" ]; then
    "${COMPOSE[@]}" run --rm -u "$(id -u):$(id -g)" k6 \
      run --insecure-skip-tls-verify "/k6/$script" \
      --summary-export "/results/$rel/summary.json" 2>&1 | tee "$dir/k6.log"
  else
    need k6
    echo "Running k6 from host against $GATEWAY_HOST (external mode)..."
    K6_URL="$GATEWAY_HOST" \
      k6 run --insecure-skip-tls-verify "k6/$script" \
      --summary-export "$dir/summary.json" 2>&1 | tee "$dir/k6.log"
  fi

  write_manifest "$dir"
  echo "results: $dir/"
  ls -la "$dir"
}

cmd_stats() {
  curl -fsS "$SIM_HOST/__sim/stats" | json
}

cmd_check() {
  local ok=0
  echo "== containers =="
  docker ps --filter "name=atm-" --format 'table {{.Names}}\t{{.Status}}' || true

  echo; echo "== gateway health =="
  local hs
  hs="$(docker inspect -f '{{.State.Health.Status}}' "$GATEWAY_CONTAINER" 2>/dev/null || echo missing)"
  echo "health status: $hs"
  [ "$hs" = "healthy" ] || ok=1

  echo; echo "== actuator =="
  curl -fsSk "$GATEWAY_HOST/actuator/health" | json || { echo "actuator unreachable"; ok=1; }

  echo; echo "== prometheus targets =="
  curl -fsS "http://127.0.0.1:${PROM_HOST_PORT:-9090}/api/v1/targets" \
    | json '.data.activeTargets | map({scrapeUrl: .labels.instance, health: .health, lastError: .lastError})' \
    || { echo "prometheus unreachable"; ok=1; }

  echo; echo "== gateway metrics present? (run a smoke first if empty) =="
  local n
  n="$(curl -fsSk "$GATEWAY_HOST/actuator/prometheus" 2>/dev/null | grep -c '^spring_cloud_gateway_requests' || true)"
  echo "spring_cloud_gateway_requests* series lines: ${n:-0}"
  n="$(curl -fsSk "$GATEWAY_HOST/actuator/prometheus" 2>/dev/null | grep -c '^reactor_netty_connection_provider' || true)"
  echo "reactor_netty_connection_provider* series lines: ${n:-0} (pool gauges appear after first traffic)"

  echo; echo "== simulator =="
  curl -fsS "$SIM_HOST/healthz" && echo " (simulator ok)" || { echo "simulator unreachable"; ok=1; }

  echo
  if [ "$ok" -eq 0 ]; then echo "CHECK PASSED"; else echo "CHECK FAILED (see above)"; fi
  return "$ok"
}

cmd_logs() { "${COMPOSE[@]}" logs -f "$@"; }
cmd_ps() { "${COMPOSE[@]}" ps "$@"; }
cmd_config() { "${COMPOSE[@]}" config "$@"; }

usage() { sed -n '2,30p' "$0" | sed 's/^# \{0,1\}//'; }

main() {
  local cmd="${1:-}"; [ $# -gt 0 ] && shift || true
  case "$cmd" in
    build) cmd_build "$@" ;;
    up) cmd_up "$@" ;;
    down) cmd_down "$@" ;;
    profile) cmd_profile "$@" ;;
    k6) cmd_k6 "$@" ;;
    manifest) cmd_manifest "$@" ;;
    stats) cmd_stats "$@" ;;
    check) cmd_check "$@" ;;
    logs) cmd_logs "$@" ;;
    ps) cmd_ps "$@" ;;
    config) cmd_config "$@" ;;
    ""|help|-h|--help) usage ;;
    *) usage; die "unknown command: $cmd" ;;
  esac
}

main "$@"