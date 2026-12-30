package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func testConfig() Config {
	return Config{
		Port:         0,
		BaseLatency:  0,
		Jitter:       0,
		Seed:         42,
		PayloadBytes: 1024,
		Status:       200,
		ErrorRate:    0,
		ErrorStatus:  500,
		ErrorMode:    "status",
		MaxSamples:   1000,
	}
}

func newTestServer(t *testing.T, cfg Config) *httptest.Server {
	t.Helper()
	sim := NewSimulator(cfg)
	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", sim.HandleHealth)
	mux.HandleFunc("/metrics", sim.HandleMetrics)
	mux.HandleFunc("/__sim/stats", sim.HandleStats)
	mux.HandleFunc("/__sim/reset", sim.HandleReset)
	mux.HandleFunc("/", sim.HandleUpstream)
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	return srv
}

func TestHealthEndpoint(t *testing.T) {
	srv := newTestServer(t, testConfig())
	res, err := http.Get(srv.URL + "/healthz")
	if err != nil {
		t.Fatalf("health request failed: %v", err)
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		t.Fatalf("health status = %d, want 200", res.StatusCode)
	}
	var body map[string]any
	if err := json.NewDecoder(res.Body).Decode(&body); err != nil {
		t.Fatalf("health body decode: %v", err)
	}
	if body["status"] != "ok" {
		t.Fatalf("health status field = %v, want ok", body["status"])
	}
}

func TestCatchAllServesUnknownPaths(t *testing.T) {
	srv := newTestServer(t, testConfig())
	// Paths produced by SetPath/RewritePath/PrefixPath rewrites must all work.
	for _, path := range []string{
		"/webatm/post-service",
		"/health/v1/getBarcode",
		"/api/config",
		"/rahsam-api/v1/command/request",
		"/updates/manifest.json",
		"/api/v1/terminals/TERM-1/profile",
		"/some/unknown/path",
	} {
		res, err := http.Post(srv.URL+path, "application/json", strings.NewReader(`{}`))
		if err != nil {
			t.Fatalf("POST %s failed: %v", path, err)
		}
		res.Body.Close()
		if res.StatusCode != 200 {
			t.Fatalf("POST %s status = %d, want 200", path, res.StatusCode)
		}
	}
}

func TestPayloadSizeExact(t *testing.T) {
	for _, target := range []int{512, 1024, 4096, 65536} {
		cfg := testConfig()
		cfg.PayloadBytes = target
		srv := newTestServer(t, cfg)
		res, err := http.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
		if err != nil {
			t.Fatalf("POST failed: %v", err)
		}
		body, _ := io.ReadAll(res.Body)
		res.Body.Close()
		if len(body) != target {
			t.Fatalf("payload len = %d, want %d", len(body), target)
		}
	}
}

func TestStatusOverride(t *testing.T) {
	cfg := testConfig()
	cfg.Status = 201
	srv := newTestServer(t, cfg)
	res, err := http.Post(srv.URL+"/api/config", "application/json", strings.NewReader(`{}`))
	if err != nil {
		t.Fatalf("POST failed: %v", err)
	}
	res.Body.Close()
	if res.StatusCode != 201 {
		t.Fatalf("status = %d, want 201", res.StatusCode)
	}
}

func TestCorrelationIDEchoAndGeneration(t *testing.T) {
	srv := newTestServer(t, testConfig())

	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/webatm/post-service", strings.NewReader(`{}`))
	req.Header.Set("X-Correlation-ID", "perf-run-123")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("POST failed: %v", err)
	}
	res.Body.Close()
	if got := res.Header.Get("X-Correlation-ID"); got != "perf-run-123" {
		t.Fatalf("correlation header = %q, want perf-run-123", got)
	}

	res2, err := http.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
	if err != nil {
		t.Fatalf("POST failed: %v", err)
	}
	res2.Body.Close()
	if got := res2.Header.Get("X-Correlation-ID"); len(got) != 32 {
		t.Fatalf("generated correlation header = %q, want 32 hex chars", got)
	}
}

func TestDeterministicLatencyRespected(t *testing.T) {
	cfg := testConfig()
	cfg.BaseLatency = 60 * time.Millisecond
	cfg.Deterministic = true
	srv := newTestServer(t, cfg)

	start := time.Now()
	res, err := http.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
	elapsed := time.Since(start)
	if err != nil {
		t.Fatalf("POST failed: %v", err)
	}
	res.Body.Close()
	if elapsed < 60*time.Millisecond {
		t.Fatalf("elapsed = %s, want >= 60ms base latency", elapsed)
	}
}

func TestJitterSequenceReproducibleWithSameSeed(t *testing.T) {
	cfg := testConfig()
	cfg.Jitter = 20 * time.Millisecond
	a := NewSimulator(cfg)
	b := NewSimulator(cfg)
	for i := 0; i < 100; i++ {
		ja, jb := a.nextJitter(), b.nextJitter()
		if ja != jb {
			t.Fatalf("jitter sequence diverged at %d: %s vs %s", i, ja, jb)
		}
	}
}

func TestDeterministicSuppressesJitter(t *testing.T) {
	cfg := testConfig()
	cfg.Jitter = 20 * time.Millisecond
	cfg.Deterministic = true
	s := NewSimulator(cfg)
	for i := 0; i < 10; i++ {
		if j := s.nextJitter(); j != 0 {
			t.Fatalf("deterministic jitter = %s, want 0", j)
		}
	}
}

func TestDeterministicErrorSchedule(t *testing.T) {
	cfg := testConfig()
	cfg.ErrorRate = 0.2
	cfg.Deterministic = true
	cfg.ErrorMode = "status"
	cfg.ErrorStatus = 503
	srv := newTestServer(t, cfg)

	errorCount := 0
	for i := 0; i < 10; i++ {
		res, err := http.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
		if err != nil {
			t.Fatalf("POST %d failed: %v", i, err)
		}
		res.Body.Close()
		if res.StatusCode == 503 {
			errorCount++
		}
	}
	// Cumulative schedule with rate 0.2 => errors on requests #5 and #10.
	if errorCount != 2 {
		t.Fatalf("error count = %d, want 2 (requests #5 and #10)", errorCount)
	}
}

func TestErrorInjectorRates(t *testing.T) {
	cases := []struct {
		rate float64
		want int // exact error count over 1000 requests
	}{
		{0, 0},
		{0.1, 100},
		{0.25, 250},
		{0.4, 400},
		{0.5, 500},
		{1.0, 1000},
	}
	for _, c := range cases {
		e := newErrorInjector(c.rate)
		got := 0
		for i := 0; i < 1000; i++ {
			if e.next() {
				got++
			}
		}
		if got != c.want {
			t.Fatalf("rate %v: errors = %d, want %d over 1000 requests", c.rate, got, c.want)
		}
	}
}

func TestErrorInjectorFractionalRateWithinOne(t *testing.T) {
	// Rates that are not near unit fractions must stay within one error of
	// rate*N over any window; the old round(1/rate) period scheme failed this
	// (e.g. 0.4 -> period 3 -> 33.3% instead of 40%).
	for _, rate := range []float64{0.07, 0.33, 0.4, 0.67} {
		e := newErrorInjector(rate)
		const n = 997 // prime window
		got := 0
		for i := 0; i < n; i++ {
			if e.next() {
				got++
			}
		}
		want := int(rate * n)
		if got < want || got > want+1 {
			t.Fatalf("rate %v: errors = %d, want within [%d, %d] over %d requests", rate, got, want, want+1, n)
		}
	}
}

func TestErrorInjectorSequenceReproducible(t *testing.T) {
	a := newErrorInjector(0.4)
	b := newErrorInjector(0.4)
	for i := 0; i < 10000; i++ {
		if a.next() != b.next() {
			t.Fatalf("sequences diverged at request %d", i+1)
		}
	}
}

func TestDeterministicErrorScheduleUnusualRate(t *testing.T) {
	cfg := testConfig()
	cfg.ErrorRate = 0.4
	cfg.Deterministic = true
	cfg.ErrorStatus = 500
	srv := newTestServer(t, cfg)

	const n = 100
	errorCount := 0
	for i := 0; i < n; i++ {
		res, err := http.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
		if err != nil {
			t.Fatalf("POST %d failed: %v", i, err)
		}
		res.Body.Close()
		if res.StatusCode == 500 {
			errorCount++
		}
	}
	if errorCount != 40 {
		t.Fatalf("error count = %d, want 40 (rate 0.4 over %d sequential requests)", errorCount, n)
	}
}

func TestDropModeClosesConnection(t *testing.T) {
	cfg := testConfig()
	cfg.ErrorRate = 1.0
	cfg.ErrorMode = "drop"
	srv := newTestServer(t, cfg)

	client := &http.Client{Timeout: 5 * time.Second}
	res, err := client.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
	if err == nil {
		res.Body.Close()
		t.Fatal("expected connection error in drop mode, got a response")
	}
}

func TestErrorStatusMode(t *testing.T) {
	cfg := testConfig()
	cfg.ErrorRate = 1.0
	cfg.ErrorMode = "status"
	cfg.ErrorStatus = 502
	srv := newTestServer(t, cfg)

	res, err := http.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
	if err != nil {
		t.Fatalf("POST failed: %v", err)
	}
	res.Body.Close()
	if res.StatusCode != 502 {
		t.Fatalf("status = %d, want 502", res.StatusCode)
	}
}

func TestStatsAggregationAndReset(t *testing.T) {
	srv := newTestServer(t, testConfig())

	for i := 0; i < 3; i++ {
		res, _ := http.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
		res.Body.Close()
	}
	res, _ := http.Post(srv.URL+"/api/config", "application/json", strings.NewReader(`{}`))
	res.Body.Close()

	var stats statsJSON
	sres, err := http.Get(srv.URL + "/__sim/stats")
	if err != nil {
		t.Fatalf("stats request failed: %v", err)
	}
	if err := json.NewDecoder(sres.Body).Decode(&stats); err != nil {
		t.Fatalf("stats decode: %v", err)
	}
	sres.Body.Close()

	if stats.TotalRequests != 4 {
		t.Fatalf("totalRequests = %d, want 4", stats.TotalRequests)
	}
	ep, ok := stats.Endpoints["/webatm/post-service"]
	if !ok || ep.Count != 3 {
		t.Fatalf("endpoint /webatm/post-service count = %v (ok=%v), want 3", ep.Count, ok)
	}
	if ep.LatencyMs["samples"] != 3 {
		t.Fatalf("latency samples = %v, want 3", ep.LatencyMs["samples"])
	}

	rres, err := http.Post(srv.URL+"/__sim/reset", "application/json", strings.NewReader(`{}`))
	if err != nil {
		t.Fatalf("reset failed: %v", err)
	}
	rres.Body.Close()

	var stats2 statsJSON
	sres2, _ := http.Get(srv.URL + "/__sim/stats")
	if err := json.NewDecoder(sres2.Body).Decode(&stats2); err != nil {
		t.Fatalf("stats decode after reset: %v", err)
	}
	sres2.Body.Close()
	if stats2.TotalRequests != 0 || len(stats2.Endpoints) != 0 {
		t.Fatalf("stats after reset = %+v, want empty", stats2)
	}
}

func TestMetricsEndpointPrometheusFormat(t *testing.T) {
	srv := newTestServer(t, testConfig())

	res, _ := http.Post(srv.URL+"/webatm/post-service", "application/json", strings.NewReader(`{}`))
	res.Body.Close()

	mres, err := http.Get(srv.URL + "/metrics")
	if err != nil {
		t.Fatalf("metrics request failed: %v", err)
	}
	body, _ := io.ReadAll(mres.Body)
	mres.Body.Close()
	text := string(body)

	for _, want := range []string{
		"# TYPE sim_requests_total counter",
		`sim_requests_total{path="/webatm/post-service"} 1`,
		"# TYPE sim_request_duration_seconds histogram",
		`sim_request_duration_seconds_count{path="/webatm/post-service"} 1`,
		`le="+Inf"`,
	} {
		if !strings.Contains(text, want) {
			t.Fatalf("metrics output missing %q:\n%s", want, text)
		}
	}
}

func TestEnvParsingDefaults(t *testing.T) {
	t.Setenv("SIM_PORT", "")
	t.Setenv("SIM_BASE_LATENCY_MS", "25")
	t.Setenv("SIM_SEED", "7")
	t.Setenv("SIM_DETERMINISTIC", "true")
	t.Setenv("SIM_ERROR_MODE", "bogus")
	cfg := LoadConfig()
	if cfg.Port != 8080 {
		t.Fatalf("port = %d, want default 8080", cfg.Port)
	}
	if cfg.BaseLatency != 25*time.Millisecond {
		t.Fatalf("latency = %s, want 25ms", cfg.BaseLatency)
	}
	if cfg.Seed != 7 {
		t.Fatalf("seed = %d, want 7", cfg.Seed)
	}
	if !cfg.Deterministic {
		t.Fatal("deterministic = false, want true")
	}
	if cfg.ErrorMode != "status" {
		t.Fatalf("error mode = %q, want fallback status", cfg.ErrorMode)
	}
}
