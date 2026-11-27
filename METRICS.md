# Metrics — bidders

The bidders service exposes its metrics at `GET /actuator/prometheus` (`micrometer-registry-prometheus`).
VictoriaMetrics scrapes them under `job="bidders"`: `vmagent` in the cluster, the Compose VictoriaMetrics single
locally (`ssp-ming-exchange/observability/prometheus.yml`). Verified on 17/11/2026 against VictoriaMetrics, last 7 days
of data.

## Custom metrics

`BidderMetrics` (`metrics/BidderMetrics.java`) records all of them. The table lists the Prometheus names.

| Metric | Type | Labels | Meaning |
|---|---|---|---|
| `bidders_requests_total` | counter | `bidder`, `outcome`, `reason` | Bid requests answered, and why a bidder passed |
| `bidders_bid_price_usd_cpm` | summary: `_count`, `_sum`, `_max` | `bidder` | Prices bid, in USD CPM |
| `bidders_latency_simulated_seconds` | timer: `_count`, `_sum`, `_max` | `bidder` | Latency the bidder simulated before answering (`latencyMs` ± `jitterMs`) |

### Label values

These are all the values the code can emit.

| Label | Metric | Values |
|---|---|---|
| `bidder` | all three | bidder `key` from the `bidders` collection: `alpha`, `beta`, `gamma`; `unknown` for a key not in the catalog |
| `outcome` | `bidders_requests_total` | `BID`, `NO_BID`, `UNKNOWN` |
| `reason` | `bidders_requests_total` | `none` (BID or UNKNOWN), `BID_RATE` (bid-rate roll missed), `NO_MATCH` (no creative fit format, size, video or floor) |

### Example queries

Rates are per second. `$__rate_interval` is Grafana's; outside Grafana use a window such as `[1m]`.

```promql
# bidders_requests_total — requests per second by bidder and outcome
sum by (bidder, outcome) (rate(bidders_requests_total[$__rate_interval]))

# bidders_requests_total — why each bidder passed (BID_RATE vs NO_MATCH)
sum by (bidder, reason) (rate(bidders_requests_total{outcome="NO_BID"}[$__rate_interval]))

# bidders_requests_total — requests for an unknown bidder key (a config typo in the exchange)
sum(rate(bidders_requests_total{outcome="UNKNOWN"}[$__rate_interval]))

# bidders_bid_price_usd_cpm — average bid price per bidder, in USD CPM
sum by (bidder) (rate(bidders_bid_price_usd_cpm_sum[$__rate_interval]))
  / sum by (bidder) (rate(bidders_bid_price_usd_cpm_count[$__rate_interval]))

# bidders_bid_price_usd_cpm — highest recent bid per bidder, in USD CPM
max by (bidder) (bidders_bid_price_usd_cpm_max)

# bidders_latency_simulated_seconds — average simulated latency per bidder, in seconds
sum by (bidder) (rate(bidders_latency_simulated_seconds_sum[$__rate_interval]))
  / sum by (bidder) (rate(bidders_latency_simulated_seconds_count[$__rate_interval]))

# bidders_latency_simulated_seconds — slowest recent simulated latency per bidder, in seconds
max by (bidder) (bidders_latency_simulated_seconds_max)

# Cross-service — bids sent here vs bids the exchange received, per bidder (a gap = bids lost to exchange timeouts)
sum by (bidder) (rate(bidders_requests_total{outcome="BID"}[$__rate_interval]))
  - sum by (bidder) (rate(exchange_bidder_requests_total{outcome="BID"}[$__rate_interval]))
```

## Built-in metrics

Spring Boot and Micrometer export these without any code in the bidders service.

| Group | Metrics | What they show |
|---|---|---|
| HTTP server | `http_server_requests_seconds_*`, `http_server_requests_active_seconds_*` | Requests served, by `uri`, `method`, `status`, `outcome`; `/bid/{bidderKey}` is the bid endpoint (200 bid, 204 no-bid, 404 unknown key) |
| MongoDB driver | `mongodb_driver_commands_seconds_*`, `mongodb_driver_pool_*` | Mongo command times; connection pool size, checked-out, wait queue, checkout failures |
| Spring Data | `spring_data_repository_invocations_seconds_*` | Repository calls (catalog refreshes) |
| Scheduled tasks | `tasks_scheduled_execution_seconds_*`, `tasks_scheduled_execution_active_seconds_*` | `@Scheduled` runs, such as the 30 s catalog refresh |
| JVM memory | `jvm_memory_used_bytes`, `jvm_memory_committed_bytes`, `jvm_memory_max_bytes`, `jvm_memory_usage_after_gc`, `jvm_buffer_*` | Heap and non-heap by `area` and `id`; direct and mapped buffers |
| JVM GC | `jvm_gc_pause_seconds_*`, `jvm_gc_concurrent_phase_time_seconds_*`, `jvm_gc_cpu_time_ns_total`, `jvm_gc_overhead`, `jvm_gc_memory_allocated_bytes_total`, `jvm_gc_memory_promoted_bytes_total`, `jvm_gc_live_data_size_bytes`, `jvm_gc_max_data_size_bytes` | Pauses by `cause` and `action`, allocation and promotion rates, GC CPU share |
| JVM threads and classes | `jvm_threads_*`, `jvm_classes_*`, `jvm_compilation_time_ms_total`, `jvm_info` | Platform threads by `state` (virtual threads are not counted), loaded classes, JIT time, JVM version |
| Process and system | `process_*`, `system_cpu_usage`, `system_cpu_count`, `system_load_average_1m`, `disk_free_bytes`, `disk_total_bytes` | CPU, open files, uptime, host load, disk |
| Tomcat | `tomcat_sessions_*` | HTTP sessions (unused; always near 0) |
| Logging | `logback_events_total` | Log lines by `level` |
| Startup | `application_started_time_seconds`, `application_ready_time_seconds` | Time to start and to become ready |

VictoriaMetrics adds `up` and the `scrape_*` series itself for each scrape. `up{job="bidders"} == 0` means it is down.
The bidders service makes no outbound HTTP calls, so it has no `http_client_*` metrics.

## Notes

- **Percentiles: HTTP server only** (since 24/11/2026). `http_server_requests_seconds_bucket` exists, so
  `histogram_quantile(0.99, sum by (le) (rate(http_server_requests_seconds_bucket[1m])))` gives p99.
  `HTTP_SERVER_HISTOGRAM_ENABLED=false` turns the buckets off. No other timer or summary exports `_bucket` series. For
  those, use `_sum / _count` for the average and `_max` for the worst case.
- **Bucket boundaries.** Micrometer's generated ladder plus exact `slo` boundaries at 25, 50, 100, 200, **250, 300,
  350** and 500 ms (`management.metrics.distribution.slo`). Between ladder boundaries `histogram_quantile` assumes an
  even spread, so a percentile is only as precise as its bucket. Check: a p99 above `_max` means the bucket is too wide,
  not that requests were slow. The 250/300/350 ms boundaries are the auction deadlines, so the share of requests over a
  deadline is exact: `1 - sum(rate(..._bucket{le="0.3"}[1m])) / sum(rate(..._bucket{le="+Inf"}[1m]))`.
- **`_max` is recent, not all-time.** Micrometer decays it over about 2 minutes.
- **No timeouts here.** The bidders service does not know when the exchange gave up on a call. Compare
  `bidders_latency_simulated_seconds` with the exchange's `exchange_bidder_requests_total{outcome="TIMEOUT"}`.
- **Exchange side.** The exchange's metrics are listed in `ssp-ming-exchange/METRICS.md`.
