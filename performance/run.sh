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
#   profile A|B|C|D|E|F|G|G-control
#                         Write profile limits into .env (then: up -d --force-recreate gateway)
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

# Load .env (if present) WITHOUT overriding variables already set in the shell
# environment (same precedence docker compose uses for interpolation), so
# manifests and status output reflect the effective configuration.
load_dotenv() {
  [ -f .env ] || return 0
  local line key val
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in ''|'#'*) continue ;; esac
    key="${line%%=*}"
    val="${line#*=}"
    case "$key" in ''|*[!A-Za-z0-9_]*) continue ;; esac
    val="${val%$'\r'}"
    if [ "${#val}" -ge 2 ]; then
      case "$val" in
        \"*\") val="${val:1:${#val}-2}" ;;
        \'*\') val="${val:1:${#val}-2}" ;;
      esac
    fi
    if [ -z "${!key+x}" ]; then
      export "$key=$val"
    fi
  done < .env
}
load_dotenv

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
# Registry digests (RepoDigests) — distinct from the image config ID above.
# Locally-built images have none (empty string).
image_digests() { docker image inspect --format '{{range .RepoDigests}}{{.}} {{end}}' "$1" 2>/dev/null || true; }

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
  local p="${1:-}" mem cpus res heap pool
  case "$p" in
    A) mem=2g; cpus=2; res=1g; heap=60.0; pool=4000 ;;
    B) mem=4g; cpus=2; res=2g; heap=70.0; pool=4000 ;;
    C) mem=8g; cpus=2; res=4g; heap=75.0; pool=4000 ;;
    D) mem=8g; cpus=4; res=4g; heap=75.0; pool=4000 ;;
    E) mem=8g; cpus=4; res=4g; heap=85.0; pool=4000 ;;
    # F: aggressive maximum-performance experiment. Same limits as D/E with
    # 90% heap, plus a 10,000-connection pool PER remote host:port. In the
    # performance harness all upstreams map to ONE simulator origin, so this
    # is the total outbound ceiling (a nine-origin deployment would multiply
    # it — see README "Benchmark profiles").
    # Pool acquire timeout stays at the application default (5000 ms).
    F) mem=8g; cpus=4; res=4g; heap=90.0; pool=10000 ;;
    # G: per-node candidate for a potential two-node production deployment:
    # half the resources of D (4 GiB / 2 CPUs) at 75% heap (~3 GiB), with a
    # 6,000-connection pool instead of the 4,000 application default. G-control
    # is the IDENTICAL 4 GiB / 2 CPU / 75% heap setup with the default 4,000
    # pool, so a G-vs-G-control comparison isolates the pool change. In this
    # harness all upstreams map to ONE simulator origin, so the pool value is
    # the total outbound ceiling. Pool acquire timeout stays at the
    # application default (5000 ms).
    G) mem=4g; cpus=2; res=2g; heap=75.0; pool=6000 ;;
    G-control) mem=4g; cpus=2; res=2g; heap=75.0; pool=4000 ;;
    *) die "usage: $0 profile A|B|C|D|E|F|G|G-control  (heap via MaxRAMPercentage: A=60% B=70% C=75% D=75% E=85% F=90% G=75% G-control=75%; experimental starting points, not production-optimal; E and F are aggressive; G/G-control are the two-node per-node candidates)" ;;
  esac
  set_env PROFILE_MEMORY "$mem"
  set_env PROFILE_CPUS "$cpus"
  set_env PROFILE_MEMORY_RESERVATION "$res"
  set_env PROFILE_HEAP_PERCENT "$heap"
  # Profile-defined pool size, written explicitly so switching profiles never
  # leaks the previous profile's value (A-E and G-control: 4000 application
  # default, F: 10000, G: 6000).
  set_env ATM_POOL_MAX_CONNECTIONS "$pool"
  echo "Profile $p written to .env: memory=$mem cpus=$cpus heap=${heap}% ($res reserved) pool=$pool per origin"
  echo "Apply with: ${COMPOSE[*]} up -d --force-recreate gateway"
}

# --- effective workload configuration -----------------------------------------
# Script-level workload defaults, mirrored 1:1 from k6/scripts/*.js and
# k6/lib/config.js. This is the single bash-side source of truth used by
# write_manifest so the manifest records the EFFECTIVE workload (env override
# or script default) instead of empty/null values. tests/manifest_test.sh
# cross-checks these values against the k6 scripts to catch drift.
workload_defaults() { # workload_defaults <scenario> -> "key=value" lines
  case "$1" in
    smoke)
      printf 'vus=1\niterations=1\n' ;;
    baseline)
      printf 'vus=2\nduration=1m\n' ;;
    ramp-up)
      printf 'startVUs=1\npreAllocatedVUs=50\nmaxVUs=500\nstages=30s:50,30s:200,30s:0\n' ;;
    sustained)
      printf 'rate=50\nduration=5m\npreAllocatedVUs=50\nmaxVUs=500\n' ;;
    spike)
      printf 'preAllocatedVUs=50\nmaxVUs=1000\nstages=10s:10,10s:500,30s:10,30s:0\n' ;;
    stress)
      printf 'preAllocatedVUs=100\nmaxVUs=2000\nstages=30s:200,30s:400,30s:600,30s:800,30s:1000,30s:0\n' ;;
  esac
}

eff_or() { # eff_or <env_value> <default> — env wins when non-empty
  if [ -n "$1" ]; then printf '%s' "$1"; else printf '%s' "$2"; fi
}

stages_total() { # "30s:50,30s:200,30s:0" -> "90s" (seconds-based stages only)
  local total=0 part dur
  local IFS=','
  for part in $1; do
    dur="${part%%:*}"
    dur="${dur// /}"
    case "$dur" in
      *s) dur="${dur%s}" ;;
      *) return 1 ;; # non-seconds unit: total not derivable
    esac
    case "$dur" in
      ''|*[!0-9]*) return 1 ;;
    esac
    total=$((total + dur))
  done
  printf '%ss' "$total"
}

write_manifest() { # write_manifest <dir> [scenario]
  local dir="$1" scenario="${2:-}"
  need docker
  mkdir -p "$dir"
  local gateway_img="${ATM_GATEWAY_IMAGE:-atm-gateway:25}"
  local sim_img="atm-perf-upstream-simulator:local"
  local k6_img="${K6_IMAGE:-grafana/k6:latest}"
  local prom_img="${PROMETHEUS_IMAGE:-prom/prometheus:latest}"
  local grafana_img="${GRAFANA_IMAGE:-grafana/grafana:latest}"
  local k6_version prom_version
  k6_version="$(docker run --rm --entrypoint k6 "$k6_img" version -q 2>/dev/null || echo unknown)"
  prom_version="$(docker run --rm --entrypoint /bin/prometheus "$prom_img" --version 2>/dev/null | head -1 | awk '{print $3}' || echo unknown)"

  # Default executor per scenario (overridable only for ramp-up via K6_EXECUTOR).
  local executor=""
  case "$scenario" in
    smoke|baseline) executor="fixed-vus" ;;
    ramp-up) executor="$(eff_or "${K6_EXECUTOR:-}" 'ramping-arrival-rate')" ;;
    sustained) executor="constant-arrival-rate" ;;
    spike|stress) executor="ramping-arrival-rate" ;;
  esac

  # Resolve the EFFECTIVE workload configuration. Precedence mirrors k6 and
  # docker compose interpolation: shell environment (load_dotenv already
  # applied shell > .env) wins over the script defaults. Unset scenario-
  # irrelevant fields stay empty and are recorded as null.
  local d_rate="" d_duration="" d_vus="" d_iterations="" d_start_vus=""
  local d_pre_vus="" d_max_vus="" d_stages="" k v
  while IFS='=' read -r k v; do
    [ -n "$k" ] || continue
    case "$k" in
      rate) d_rate="$v" ;;
      duration) d_duration="$v" ;;
      vus) d_vus="$v" ;;
      iterations) d_iterations="$v" ;;
      startVUs) d_start_vus="$v" ;;
      preAllocatedVUs) d_pre_vus="$v" ;;
      maxVUs) d_max_vus="$v" ;;
      stages) d_stages="$v" ;;
    esac
  done < <(workload_defaults "$scenario")

  local eff_rate eff_duration eff_vus eff_iterations eff_start_vus
  local eff_pre_vus eff_max_vus eff_stages eff_p95 eff_fail_rate eff_stages_total
  eff_rate="$(eff_or "${K6_RATE:-}" "$d_rate")"
  eff_duration="$(eff_or "${K6_DURATION:-}" "$d_duration")"
  eff_vus="$(eff_or "${K6_VUS:-}" "$d_vus")"
  eff_iterations="$(eff_or "${K6_ITERATIONS:-}" "$d_iterations")"
  eff_start_vus="$(eff_or "${K6_START_VUS:-}" "$d_start_vus")"
  eff_pre_vus="$(eff_or "${K6_PREALLOCATED_VUS:-}" "$d_pre_vus")"
  eff_max_vus="$(eff_or "${K6_MAX_VUS:-}" "$d_max_vus")"
  eff_stages=""
  # Each scenario's stages come from its own override variable only.
  case "$scenario" in
    ramp-up) eff_stages="$(eff_or "${K6_RAMP_STAGES:-}" "$d_stages")" ;;
    spike) eff_stages="$(eff_or "${K6_SPIKE_STAGES:-}" "$d_stages")" ;;
    stress) eff_stages="$(eff_or "${K6_STRESS_STAGES:-}" "$d_stages")" ;;
  esac
  # k6 v2.4 validates scenario options strictly and the two ramping executors
  # accept disjoint VU fields: ramping-vus takes only startVUs. Record the
  # ignored fields as null so the manifest reflects what k6 actually applied.
  if [ "$executor" = "ramping-vus" ]; then
    eff_pre_vus=""
    eff_max_vus=""
  fi
  eff_stages_total=""
  if [ -n "$eff_stages" ]; then
    eff_stages_total="$(stages_total "$eff_stages" || true)"
    [ -n "$eff_stages_total" ] || eff_stages_total=""
  fi
  # Thresholds: p95 unset means 0 (disabled) per k6/lib/config.js; failRate
  # unset means no failure-rate threshold (recorded as null).
  eff_p95="${K6_THRESHOLD_P95_MS:-0}"
  eff_fail_rate="${K6_THRESHOLD_FAIL_RATE:-}"
  # Which K6_* variables were explicitly set (env or .env) vs. script defaults.
  local env_overrides
  env_overrides="$(env | sed -n 's/^\(K6_[A-Z0-9_]*\)=.*/\1/p' | sort | tr '\n' ' ')"

  if command -v jq >/dev/null 2>&1; then
    jq -n \
      --arg ts "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
      --arg sha "$(git_sha)" --arg branch "$(git_branch)" --arg dirty "$(git_dirty)" \
      --arg scenario "$scenario" --arg executor "$executor" \
      --arg gwImg "$gateway_img" --arg gwId "$(image_id "$gateway_img")" --arg gwDig "$(image_digests "$gateway_img")" \
      --arg simImg "$sim_img" --arg simId "$(image_id "$sim_img")" --arg simDig "$(image_digests "$sim_img")" \
      --arg k6Img "$k6_img" --arg k6Id "$(image_id "$k6_img")" --arg k6Dig "$(image_digests "$k6_img")" --arg k6Ver "$k6_version" \
      --arg promImg "$prom_img" --arg promId "$(image_id "$prom_img")" --arg promDig "$(image_digests "$prom_img")" --arg promVer "$prom_version" \
      --arg grafanaImg "$grafana_img" --arg grafanaId "$(image_id "$grafana_img")" --arg grafanaDig "$(image_digests "$grafana_img")" \
      --arg mem "${PROFILE_MEMORY:-2g}" --arg cpus "${PROFILE_CPUS:-2}" \
      --arg heapPct "${PROFILE_HEAP_PERCENT:-50.0}" --arg res "${PROFILE_MEMORY_RESERVATION:-1g}" \
      --arg pool "${ATM_POOL_MAX_CONNECTIONS:-4000}" \
      --arg simLatency "${SIM_BASE_LATENCY_MS:-10}" --arg simJitter "${SIM_LATENCY_JITTER_MS:-0}" \
      --arg simSeed "${SIM_SEED:-42}" --arg simDet "${SIM_DETERMINISTIC:-false}" \
      --arg simPayload "${SIM_PAYLOAD_BYTES:-1024}" --arg simStatus "${SIM_STATUS:-200}" \
      --arg simErr "${SIM_ERROR_RATE:-0}" --arg simErrStatus "${SIM_ERROR_STATUS:-500}" \
      --arg simErrMode "${SIM_ERROR_MODE:-status}" --arg simLog "${SIM_LOG_REQUESTS:-false}" \
      --arg simSamples "${SIM_MAX_SAMPLES:-10000}" \
      --arg k6Route "${K6_ROUTE:-/webatm/post-service}" --arg k6Method "${K6_METHOD:-POST}" \
      --arg k6Expected "${K6_EXPECTED_STATUS:-200}" --arg k6Payload "${K6_PAYLOAD_BYTES:-256}" \
      --arg k6Timeout "${K6_REQUEST_TIMEOUT:-60s}" \
      --arg rate "$eff_rate" --arg duration "$eff_duration" --arg vus "$eff_vus" \
      --arg iterations "$eff_iterations" --arg startVus "$eff_start_vus" \
      --arg preVus "$eff_pre_vus" --arg maxVus "$eff_max_vus" \
      --arg stages "$eff_stages" --arg stagesTotal "$eff_stages_total" \
      --arg p95 "$eff_p95" --arg failRate "$eff_fail_rate" \
      --arg envOverrides "$env_overrides" \
      --arg cpusHost "$(nproc)" \
      --arg memHost "$(awk '/MemTotal/ {print $2" kB"}' /proc/meminfo)" \
      --arg dockerVer "$(docker version --format '{{.Server.Version}}' 2>/dev/null || echo unknown)" \
      '
        def n: if . == "" then null else tonumber end;
        def s: if . == "" then null else . end;
        {
          timestamp: $ts,
          git: { sha: $sha, branch: $branch, dirty: ($dirty == "true") },
          workload: {
            scenario: ($scenario | s), executor: ($executor | s),
            route: $k6Route, method: $k6Method,
            payloadBytes: ($k6Payload | n), expectedStatus: ($k6Expected | n),
            requestTimeout: $k6Timeout,
            rate: ($rate | n), duration: ($duration | s), vus: ($vus | n),
            iterations: ($iterations | n), startVUs: ($startVus | n),
            preAllocatedVUs: ($preVus | n), maxVUs: ($maxVus | n),
            stages: ($stages | s), stagesTotalDuration: ($stagesTotal | s),
            thresholds: { p95Ms: ($p95 | n), failRate: ($failRate | s) },
            envOverrides: ($envOverrides | [splits(" +")] | map(select(. != "")))
          },
          images: {
            gateway: { ref: $gwImg, id: $gwId, repoDigests: ($gwDig | [splits(" +")] | map(select(. != ""))) },
            simulator: { ref: $simImg, id: $simId, repoDigests: ($simDig | [splits(" +")] | map(select(. != ""))) },
            k6: { ref: $k6Img, id: $k6Id, repoDigests: ($k6Dig | [splits(" +")] | map(select(. != ""))), version: $k6Ver },
            prometheus: { ref: $promImg, id: $promId, repoDigests: ($promDig | [splits(" +")] | map(select(. != ""))), version: $promVer },
            grafana: { ref: $grafanaImg, id: $grafanaId, repoDigests: ($grafanaDig | [splits(" +")] | map(select(. != ""))) }
          },
          profile: { memory: $mem, cpus: ($cpus | n), heapPercent: ($heapPct | n), reservation: $res },
          pool: { maxConnections: ($pool | n) },
          simulator: {
            baseLatencyMs: ($simLatency | n), latencyJitterMs: ($simJitter | n),
            seed: ($simSeed | n), deterministic: ($simDet == "true"),
            payloadBytes: ($simPayload | n), status: ($simStatus | n),
            errorRate: ($simErr | n), errorStatus: ($simErrStatus | n),
            errorMode: $simErrMode, logRequests: ($simLog == "true"),
            maxSamples: ($simSamples | n)
          },
          host: { cpus: ($cpusHost | n), memTotal: $memHost, dockerVersion: $dockerVer }
        }' > "$dir/manifest.json"
  else
    # Fallback without jq: minimal manifest via printf.
    {
      printf '{\n'
      printf '  "timestamp": "%s",\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
      printf '  "git": { "sha": "%s", "branch": "%s", "dirty": %s },\n' "$(git_sha)" "$(git_branch)" "$(git_dirty)"
      printf '  "workload": { "scenario": "%s", "executor": "%s", "route": "%s", "method": "%s", "payloadBytes": %s, "expectedStatus": %s, "requestTimeout": "%s", "rate": %s, "duration": %s, "vus": %s, "iterations": %s, "startVUs": %s, "preAllocatedVUs": %s, "maxVUs": %s, "stages": %s, "stagesTotalDuration": %s, "thresholds": { "p95Ms": %s, "failRate": %s } },\n' \
        "$scenario" "$executor" "${K6_ROUTE:-/webatm/post-service}" "${K6_METHOD:-POST}" \
        "${K6_PAYLOAD_BYTES:-256}" "${K6_EXPECTED_STATUS:-200}" "${K6_REQUEST_TIMEOUT:-60s}" \
        "$([ -n "$eff_rate" ] && echo "$eff_rate" || echo null)" \
        "$([ -n "$eff_duration" ] && echo "\"$eff_duration\"" || echo null)" \
        "$([ -n "$eff_vus" ] && echo "$eff_vus" || echo null)" \
        "$([ -n "$eff_iterations" ] && echo "$eff_iterations" || echo null)" \
        "$([ -n "$eff_start_vus" ] && echo "$eff_start_vus" || echo null)" \
        "$([ -n "$eff_pre_vus" ] && echo "$eff_pre_vus" || echo null)" \
        "$([ -n "$eff_max_vus" ] && echo "$eff_max_vus" || echo null)" \
        "$([ -n "$eff_stages" ] && echo "\"$eff_stages\"" || echo null)" \
        "$([ -n "$eff_stages_total" ] && echo "\"$eff_stages_total\"" || echo null)" \
        "$eff_p95" "$([ -n "$eff_fail_rate" ] && echo "\"$eff_fail_rate\"" || echo null)"
      printf '  "images": { "gateway": { "ref": "%s", "id": "%s" }, "simulator": { "id": "%s" } },\n' \
        "$gateway_img" "$(image_id "$gateway_img")" "$(image_id "$sim_img")"
      printf '  "profile": { "memory": "%s", "cpus": %s, "heapPercent": %s, "reservation": "%s" },\n' \
        "${PROFILE_MEMORY:-2g}" "${PROFILE_CPUS:-2}" "${PROFILE_HEAP_PERCENT:-50.0}" "${PROFILE_MEMORY_RESERVATION:-1g}"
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
  #
  # Exit status: the pipeline ends in `tee`, and pipefail would otherwise make
  # a k6 failure abort the script before the manifest is written. Capture the
  # pipeline status, always write the manifest, then propagate k6's status.
  #
  # Observability: push k6 metrics to Prometheus via remote write
  # (experimental-prometheus-rw; the output's url= CLI param is ignored by
  # k6 v2.x, so the target comes from K6_PROMETHEUS_RW_SERVER_URL — compose
  # sets it for container mode, external mode defaults to the localhost
  # binding). Set K6_PROM_REMOTE_WRITE=off to skip the output.
  local rw_args=()
  if [ "${K6_PROM_REMOTE_WRITE:-on}" != "off" ]; then
    rw_args=(--out experimental-prometheus-rw)
  fi
  local rc=0
  if [ "$mode" = "container" ]; then
    "${COMPOSE[@]}" run --rm -u "$(id -u):$(id -g)" k6 \
      run --insecure-skip-tls-verify "${rw_args[@]}" "/k6/$script" \
      --summary-export "/results/$rel/summary.json" 2>&1 | tee "$dir/k6.log" || rc=$?
  else
    need k6
    echo "Running k6 from host against $GATEWAY_HOST (external mode)..."
    K6_URL="$GATEWAY_HOST" \
    K6_PROMETHEUS_RW_SERVER_URL="${K6_PROM_REMOTE_WRITE_URL:-http://127.0.0.1:9090/api/v1/write}" \
    K6_PROMETHEUS_RW_TREND_STATS="${K6_PROM_RW_TREND_STATS:-avg,min,max,med,p(90),p(95),p(99)}" \
      k6 run --insecure-skip-tls-verify "${rw_args[@]}" "k6/$script" \
      --summary-export "$dir/summary.json" 2>&1 | tee "$dir/k6.log" || rc=$?
  fi

  write_manifest "$dir" "$scenario"
  echo "results: $dir/"
  ls -la "$dir"
  if [ "$rc" -ne 0 ]; then
    echo "k6 exited with status $rc (thresholds/checks failed or run error)" >&2
  fi
  return "$rc"
}

cmd_stats() {
  curl -fsS "$SIM_HOST/__sim/stats" | json
}

cmd_check() {
  # Enforcement split:
  #  - INFRA checks (containers, health, actuator, scrape targets, simulator)
  #    must pass at all times.
  #  - POST-TRAFFIC checks (gateway timer + the six pool gauges) are only
  #    meaningful after routed traffic; a single probe request is issued here
  #    to force lazy per-origin pool registration, then all seven are asserted.
  # Any failure sets ok=1 and the command exits non-zero without printing
  # "CHECK PASSED".
  local ok=0
  local route="${K6_ROUTE:-/webatm/post-service}"
  local expect="${K6_EXPECTED_STATUS:-200}"

  echo "== containers =="
  docker ps --filter "name=atm-" --format 'table {{.Names}}\t{{.Status}}' || true

  echo; echo "== gateway health (infra) =="
  local hs
  hs="$(docker inspect -f '{{.State.Health.Status}}' "$GATEWAY_CONTAINER" 2>/dev/null || echo missing)"
  echo "health status: $hs"
  if [ "$hs" != "healthy" ]; then echo "FAIL: gateway container not healthy"; ok=1; fi

  echo; echo "== actuator (infra) =="
  if curl -fsSk "$GATEWAY_HOST/actuator/health" | json >/dev/null; then
    echo "actuator reachable"
  else
    echo "FAIL: actuator unreachable at $GATEWAY_HOST"
    ok=1
  fi

  echo; echo "== prometheus targets (infra) =="
  local tjson nbad
  if ! tjson="$(curl -fsS "http://127.0.0.1:${PROM_HOST_PORT:-9090}/api/v1/targets" 2>/dev/null)"; then
    echo "FAIL: prometheus unreachable at http://127.0.0.1:${PROM_HOST_PORT:-9090}"
    ok=1
  elif command -v jq >/dev/null 2>&1; then
    printf '%s' "$tjson" | jq -r '.data.activeTargets[] | "  \(.labels.instance) -> \(.health)\(if .lastError and .lastError != "" then " (\(.lastError))" else "" end)"'
    nbad="$(printf '%s' "$tjson" | jq '[.data.activeTargets[] | select(.health != "up")] | length')"
    if [ "$nbad" != "0" ]; then
      echo "FAIL: $nbad scrape target(s) not up"
      ok=1
    else
      echo "  all targets up"
    fi
  else
    if ! printf '%s' "$tjson" | python3 -c '
import json, sys
d = json.load(sys.stdin)
bad = 0
for t in d["data"]["activeTargets"]:
    inst = t.get("labels", {}).get("instance", "?")
    err = t.get("lastError", "")
    print("  %s -> %s%s" % (inst, t["health"], (" (" + err + ")") if err else ""))
    if t["health"] != "up":
        bad += 1
print("  all targets up" if bad == 0 else "FAIL: %d scrape target(s) not up" % bad)
sys.exit(1 if bad else 0)
'; then
      ok=1
    fi
  fi

  echo; echo "== routed probe (forces lazy per-origin pool registration) =="
  local code
  code="$(curl -sk -o /dev/null -w '%{http_code}' -X POST \
    -H 'Content-Type: application/json' \
    -H "X-Correlation-ID: perf-check-$(date +%s)" \
    -d '{"terminalId":"PERF-CHECK","txnType":"BALANCE"}' \
    "$GATEWAY_HOST$route" 2>/dev/null || echo 000)"
  if [ "$code" = "$expect" ]; then
    echo "  POST $route -> $code (ok)"
  else
    echo "FAIL: POST $route -> $code (want $expect)"
    ok=1
  fi

  echo; echo "== gateway metrics (post-probe) =="
  local metrics n
  metrics="$(curl -fsSk "$GATEWAY_HOST/actuator/prometheus" 2>/dev/null || true)"
  n="$(printf '%s\n' "$metrics" | grep -c '^spring_cloud_gateway_requests' || true)"
  echo "  spring_cloud_gateway_requests* series lines: ${n:-0}"
  if [ "${n:-0}" -gt 0 ]; then
    echo "  gateway timer metrics present"
  else
    echo "FAIL: gateway timer metrics missing after probe"
    ok=1
  fi
  local g
  for g in total active idle max max_pending pending; do
    if printf '%s\n' "$metrics" | grep -q "^reactor_netty_connection_provider_${g}_connections"; then
      echo "  pool gauge reactor_netty_connection_provider_${g}_connections: present"
    else
      echo "FAIL: pool gauge reactor_netty_connection_provider_${g}_connections missing"
      ok=1
    fi
  done

  echo; echo "== simulator (infra) =="
  if curl -fsS "$SIM_HOST/healthz" >/dev/null 2>&1; then
    echo "  simulator reachable"
  else
    echo "FAIL: simulator unreachable at $SIM_HOST"
    ok=1
  fi

  echo
  if [ "$ok" -eq 0 ]; then
    echo "CHECK PASSED"
    return 0
  fi
  echo "CHECK FAILED (see FAIL lines above)"
  return 1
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