// Command upstream-simulator is a lightweight, deterministic HTTP stand-in for
// all ATM gateway upstreams (SIP, Portal, Health, Profiler, Customer, Rahsam,
// Update, Monitoring gRPC origin). It answers every path the gateway routes
// can produce (including SetPath/RewritePath/PrefixPath rewritten targets)
// with a configurable latency, payload size and status code, so load tests
// measure the gateway instead of real bank services.
//
// Configuration is environment-variable only (see README.md). With
// SIM_DETERMINISTIC=true latency is fixed and error injection follows a
// cumulative schedule, so the injected error SEQUENCE is reproducible for a
// given rate; measured end-to-end latency still varies with system timing.
//
// NOTE: the gateway reaches this simulator over cleartext HTTP, so HTTP/2 is
// never negotiated (Reactor Netty does not use h2c for http:// origins).
// Testing in this environment does NOT validate TLS ALPN or outbound HTTP/2.
package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"log"
	"math"
	mrand "math/rand"
	"net/http"
	"os"
	"os/signal"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// Config holds every tunable of the simulator, parsed from the environment.
type Config struct {
	Port          int
	BaseLatency   time.Duration
	Jitter        time.Duration
	Seed          int64
	Deterministic bool
	PayloadBytes  int
	Status        int
	ErrorRate     float64
	ErrorStatus   int
	ErrorMode     string // "status" (respond with error status) or "drop" (close connection)
	LogRequests   bool
	MaxSamples    int // reservoir capacity per endpoint for percentile estimation
}

func envStr(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}

func envInt(key string, def int) int {
	if v := os.Getenv(key); v != "" {
		if n, err := strconv.Atoi(v); err == nil {
			return n
		}
		log.Printf("WARN: %s=%q is not an integer, using default %d", key, v, def)
	}
	return def
}

func envFloat(key string, def float64) float64 {
	if v := os.Getenv(key); v != "" {
		if f, err := strconv.ParseFloat(v, 64); err == nil {
			return f
		}
		log.Printf("WARN: %s=%q is not a number, using default %v", key, v, def)
	}
	return def
}

func envBool(key string, def bool) bool {
	if v := os.Getenv(key); v != "" {
		if b, err := strconv.ParseBool(v); err == nil {
			return b
		}
		log.Printf("WARN: %s=%q is not a boolean, using default %v", key, v, def)
	}
	return def
}

// LoadConfig reads the simulator configuration from the environment.
func LoadConfig() Config {
	mode := envStr("SIM_ERROR_MODE", "status")
	if mode != "status" && mode != "drop" {
		log.Printf("WARN: SIM_ERROR_MODE=%q unknown, using \"status\"", mode)
		mode = "status"
	}
	return Config{
		Port:          envInt("SIM_PORT", 8080),
		BaseLatency:   time.Duration(envInt("SIM_BASE_LATENCY_MS", 10)) * time.Millisecond,
		Jitter:        time.Duration(envInt("SIM_LATENCY_JITTER_MS", 0)) * time.Millisecond,
		Seed:          int64(envInt("SIM_SEED", 42)),
		Deterministic: envBool("SIM_DETERMINISTIC", false),
		PayloadBytes:  envInt("SIM_PAYLOAD_BYTES", 1024),
		Status:        envInt("SIM_STATUS", 200),
		ErrorRate:     envFloat("SIM_ERROR_RATE", 0),
		ErrorStatus:   envInt("SIM_ERROR_STATUS", 500),
		ErrorMode:     mode,
		LogRequests:   envBool("SIM_LOG_REQUESTS", false),
		MaxSamples:    envInt("SIM_MAX_SAMPLES", 10000),
	}
}

// endpointStats accumulates per-path counters and a seeded reservoir of
// latency samples so percentiles stay stable and reproducible across runs.
type endpointStats struct {
	count    uint64
	errors   uint64
	bytesOut uint64
	latSum   time.Duration
	latMin   time.Duration
	latMax   time.Duration
	samples  []time.Duration
	hist     []uint64 // per histogram bucket; last slot is the +Inf overflow
}

// histogramBuckets in seconds, matching the /metrics exposition.
var histogramBuckets = []float64{0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10}

func newEndpointStats() *endpointStats {
	return &endpointStats{
		latMin: time.Duration(math.MaxInt64),
		hist:   make([]uint64, len(histogramBuckets)+1),
	}
}

// recordBase updates counters, latency extremes and the histogram. Reservoir
// sampling is done separately by Simulator.record under the RNG lock.
func (e *endpointStats) recordBase(lat time.Duration, bytes int, isError bool) {
	e.count++
	e.bytesOut += uint64(bytes)
	if isError {
		e.errors++
		return
	}
	e.latSum += lat
	if lat < e.latMin {
		e.latMin = lat
	}
	if lat > e.latMax {
		e.latMax = lat
	}
	secs := lat.Seconds()
	placed := false
	for i, b := range histogramBuckets {
		if secs <= b {
			e.hist[i]++
			placed = true
			break
		}
	}
	if !placed {
		e.hist[len(histogramBuckets)]++
	}
}

func (e *endpointStats) addSample(lat time.Duration, count uint64, maxSamples int, rng *mrand.Rand) {
	if len(e.samples) < maxSamples {
		e.samples = append(e.samples, lat)
		return
	}
	j := rng.Int63n(int64(count))
	if j < int64(maxSamples) {
		e.samples[j] = lat
	}
}

func (e *endpointStats) percentiles() map[string]float64 {
	out := map[string]float64{
		"minMs": 0, "meanMs": 0, "maxMs": 0,
		"p50Ms": 0, "p95Ms": 0, "p99Ms": 0, "samples": 0,
	}
	if e.count == 0 {
		return out
	}
	observed := e.count - e.errors
	out["meanMs"] = float64(e.latSum) / float64(observed) / 1e6
	if e.latMin < time.Duration(math.MaxInt64) {
		out["minMs"] = float64(e.latMin) / 1e6
	}
	out["maxMs"] = float64(e.latMax) / 1e6
	sorted := append([]time.Duration(nil), e.samples...)
	sort.Slice(sorted, func(i, j int) bool { return sorted[i] < sorted[j] })
	out["samples"] = float64(len(sorted))
	if len(sorted) > 0 {
		pct := func(p float64) float64 {
			idx := int(math.Ceil(p/100*float64(len(sorted)))) - 1
			if idx < 0 {
				idx = 0
			}
			if idx >= len(sorted) {
				idx = len(sorted) - 1
			}
			return float64(sorted[idx]) / 1e6
		}
		out["p50Ms"] = pct(50)
		out["p95Ms"] = pct(95)
		out["p99Ms"] = pct(99)
	}
	return out
}

// Simulator is the http.Handler set backing the server.
type Simulator struct {
	cfg Config

	// rngMu guards s.rng (mrand.Rand is not safe for concurrent use).
	// Lock order is always rngMu -> mu; nothing acquires rngMu while holding mu.
	rngMu sync.Mutex
	rng   *mrand.Rand // shared, seeded: jitter + reservoir + non-deterministic errors

	mu     sync.Mutex
	stats  map[string]*endpointStats
	reqNum uint64
	errInj errorInjector

	started time.Time
}

func NewSimulator(cfg Config) *Simulator {
	return &Simulator{
		cfg:     cfg,
		rng:     mrand.New(mrand.NewSource(cfg.Seed)),
		errInj:  newErrorInjector(cfg.ErrorRate),
		stats:   make(map[string]*endpointStats),
		started: time.Now(),
	}
}

func newCorrelationID() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return strconv.FormatInt(time.Now().UnixNano(), 16)
	}
	return hex.EncodeToString(b)
}

// nextJitter returns the latency offset for this request. It is driven by the
// seeded RNG, so two simulators with the same seed produce the same sequence.
// With Deterministic=true the jitter is suppressed entirely (fixed latency).
func (s *Simulator) nextJitter() time.Duration {
	if s.cfg.Deterministic || s.cfg.Jitter <= 0 {
		return 0
	}
	s.rngMu.Lock()
	defer s.rngMu.Unlock()
	span := int64(s.cfg.Jitter)
	off := s.rng.Int63n(2*span+1) - span
	return time.Duration(off) * time.Millisecond
}

// errorInjector decides error injection with a cumulative (Bresenham-style)
// schedule: the configured rate is expressed as an exact integer fraction
// num/den (scaled by 1e9), and an error is injected whenever the accumulated
// numerator reaches den. Over any window of N requests the injected count is
// exactly floor(rate*N) (within one for rates beyond 9 decimal places) —
// unlike rounding 1/rate to an integer period, which distorts rates that are
// not near unit fractions (e.g. 0.4 -> period 3 -> 33.3% instead of 40%),
// and unlike float accumulation, which drifts (0.1 over 1000 requests loses
// one error). The sequence is fully reproducible for a given rate and request
// order.
type errorInjector struct {
	num, den int64 // rate as num/den
	accum    int64
}

const errorRateScale = int64(1e9)

func newErrorInjector(rate float64) errorInjector {
	num := int64(math.Round(rate * float64(errorRateScale)))
	if num < 0 {
		num = 0
	}
	if num > errorRateScale {
		num = errorRateScale
	}
	return errorInjector{num: num, den: errorRateScale}
}

func (e *errorInjector) next() bool {
	if e.num <= 0 {
		return false
	}
	if e.num >= e.den {
		return true
	}
	e.accum += e.num
	if e.accum >= e.den {
		e.accum -= e.den
		return true
	}
	return false
}

// shouldError decides error injection. Deterministic mode uses the cumulative
// schedule above (guarded by rngMu for safe concurrent use); non-deterministic
// mode draws from the seeded RNG.
func (s *Simulator) shouldError() bool {
	if s.cfg.ErrorRate <= 0 {
		return false
	}
	if s.cfg.ErrorRate >= 1 {
		return true
	}
	s.rngMu.Lock()
	defer s.rngMu.Unlock()
	if s.cfg.Deterministic {
		return s.errInj.next()
	}
	return s.rng.Float64() < s.cfg.ErrorRate
}

// record updates per-path stats; reservoir sampling uses the seeded RNG.
func (s *Simulator) record(path string, lat time.Duration, bytes int, isError bool) {
	s.rngMu.Lock()
	defer s.rngMu.Unlock()
	s.mu.Lock()
	defer s.mu.Unlock()
	e, ok := s.stats[path]
	if !ok {
		e = newEndpointStats()
		s.stats[path] = e
	}
	e.recordBase(lat, bytes, isError)
	if !isError {
		e.addSample(lat, e.count, s.cfg.MaxSamples, s.rng)
	}
}

func (s *Simulator) buildPayload(correlationID, path string) []byte {
	body := struct {
		CorrelationID string `json:"correlationId"`
		Path          string `json:"path"`
		Payload       string `json:"payload"`
	}{CorrelationID: correlationID, Path: path, Payload: ""}
	out, err := json.Marshal(body)
	if err != nil {
		out = []byte(`{"error":"marshal"}`)
	}
	target := s.cfg.PayloadBytes
	// The empty value "" keeps its two quote bytes after padding, so filling
	// N characters grows the document by exactly N: len(out2) == len(out)+N.
	pad := target - len(out)
	if pad > 0 {
		body.Payload = strings.Repeat("A", pad)
		if out2, err := json.Marshal(body); err == nil {
			out = out2
		}
	}
	return out
}

// HandleUpstream answers every gateway-routable path (the gateway preserves
// or rewrites paths via SetPath/PrefixPath/RewritePath before forwarding, so
// a catch-all is the only robust contract).
func (s *Simulator) HandleUpstream(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	path := r.URL.Path

	cid := r.Header.Get("X-Correlation-ID")
	if cid == "" {
		cid = newCorrelationID()
	}
	w.Header().Set("X-Correlation-ID", cid)

	s.mu.Lock()
	s.reqNum++
	s.mu.Unlock()

	if s.shouldError() {
		if s.cfg.ErrorMode == "drop" {
			s.record(path, 0, 0, true)
			if hj, ok := w.(http.Hijacker); ok {
				if conn, _, err := hj.Hijack(); err == nil {
					_ = conn.Close()
					return
				}
			}
			w.WriteHeader(http.StatusInternalServerError)
			return
		}
		body := s.buildPayload(cid, path)
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(s.cfg.ErrorStatus)
		_, _ = w.Write(body)
		s.record(path, time.Since(start), len(body), true)
		if s.cfg.LogRequests {
			log.Printf("sim %s %s -> %d (injected error) cid=%s", r.Method, path, s.cfg.ErrorStatus, cid)
		}
		return
	}

	latency := s.cfg.BaseLatency + s.nextJitter()
	if latency > 0 {
		time.Sleep(latency)
	}

	body := s.buildPayload(cid, path)
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(s.cfg.Status)
	_, _ = w.Write(body)

	elapsed := time.Since(start)
	s.record(path, elapsed, len(body), false)
	if s.cfg.LogRequests {
		log.Printf("sim %s %s -> %d latency=%s cid=%s", r.Method, path, s.cfg.Status, elapsed.String(), cid)
	}
}

func (s *Simulator) HandleHealth(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]any{
		"status":        "ok",
		"uptimeSeconds": time.Since(s.started).Seconds(),
		"deterministic": s.cfg.Deterministic,
		"baseLatencyMs": s.cfg.BaseLatency.Milliseconds(),
		"payloadBytes":  s.cfg.PayloadBytes,
	})
}

type statsJSON struct {
	TotalRequests uint64                      `json:"totalRequests"`
	TotalErrors   uint64                      `json:"totalErrors"`
	TotalBytesOut uint64                      `json:"totalBytesOut"`
	Endpoints     map[string]endpointStatJSON `json:"endpoints"`
}

type endpointStatJSON struct {
	Path      string             `json:"path"`
	Count     uint64             `json:"count"`
	Errors    uint64             `json:"errors"`
	BytesOut  uint64             `json:"bytesOut"`
	LatencyMs map[string]float64 `json:"latencyMs"`
}

func (s *Simulator) HandleStats(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	out := statsJSON{Endpoints: make(map[string]endpointStatJSON, len(s.stats))}
	for path, e := range s.stats {
		out.TotalRequests += e.count
		out.TotalErrors += e.errors
		out.TotalBytesOut += e.bytesOut
		out.Endpoints[path] = endpointStatJSON{
			Path: path, Count: e.count, Errors: e.errors, BytesOut: e.bytesOut,
			LatencyMs: e.percentiles(),
		}
	}
	s.mu.Unlock()
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(out)
}

func (s *Simulator) HandleReset(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	s.stats = make(map[string]*endpointStats)
	s.reqNum = 0
	s.mu.Unlock()
	w.Header().Set("Content-Type", "application/json")
	_, _ = w.Write([]byte(`{"reset":true}` + "\n"))
}

// HandleMetrics exposes Prometheus text format so the simulator's request
// counts and latency land in the same Prometheus as the gateway's.
func (s *Simulator) HandleMetrics(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()

	var b strings.Builder
	b.WriteString("# HELP sim_requests_total Total simulated upstream requests.\n")
	b.WriteString("# TYPE sim_requests_total counter\n")
	for path, e := range s.stats {
		fmt.Fprintf(&b, "sim_requests_total{path=%q} %d\n", path, e.count)
	}
	b.WriteString("# HELP sim_errors_total Total injected-error responses.\n")
	b.WriteString("# TYPE sim_errors_total counter\n")
	for path, e := range s.stats {
		fmt.Fprintf(&b, "sim_errors_total{path=%q} %d\n", path, e.errors)
	}
	b.WriteString("# HELP sim_request_duration_seconds Simulated upstream processing latency.\n")
	b.WriteString("# TYPE sim_request_duration_seconds histogram\n")
	for path, e := range s.stats {
		cum := uint64(0)
		for i, bucket := range histogramBuckets {
			cum += e.hist[i]
			fmt.Fprintf(&b, "sim_request_duration_seconds_bucket{path=%q,le=%q} %d\n",
				path, strconv.FormatFloat(bucket, 'g', -1, 64), cum)
		}
		fmt.Fprintf(&b, "sim_request_duration_seconds_bucket{path=%q,le=\"+Inf\"} %d\n", path, e.count-e.errors)
		fmt.Fprintf(&b, "sim_request_duration_seconds_sum{path=%q} %g\n", path, e.latSum.Seconds())
		fmt.Fprintf(&b, "sim_request_duration_seconds_count{path=%q} %d\n", path, e.count-e.errors)
	}
	w.Header().Set("Content-Type", "text/plain; version=0.0.4")
	_, _ = w.Write([]byte(b.String()))
}

func main() {
	cfg := LoadConfig()
	sim := NewSimulator(cfg)

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", sim.HandleHealth)
	mux.HandleFunc("/metrics", sim.HandleMetrics)
	mux.HandleFunc("/__sim/stats", sim.HandleStats)
	mux.HandleFunc("/__sim/reset", sim.HandleReset)
	mux.HandleFunc("/", sim.HandleUpstream)

	srv := &http.Server{
		Addr:              ":" + strconv.Itoa(cfg.Port),
		Handler:           mux,
		ReadHeaderTimeout: 10 * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	errCh := make(chan error, 1)
	go func() {
		log.Printf("upstream-simulator listening on :%d (latency=%s jitter=%s seed=%d deterministic=%v payload=%dB status=%d errorRate=%v mode=%s)",
			cfg.Port, cfg.BaseLatency, cfg.Jitter, cfg.Seed, cfg.Deterministic,
			cfg.PayloadBytes, cfg.Status, cfg.ErrorRate, cfg.ErrorMode)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			errCh <- err
		}
		close(errCh)
	}()

	select {
	case err := <-errCh:
		if err != nil {
			log.Fatalf("server error: %v", err)
		}
	case <-ctx.Done():
		log.Printf("shutting down...")
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := srv.Shutdown(shutdownCtx); err != nil {
			log.Printf("graceful shutdown failed: %v", err)
		}
	}
}
