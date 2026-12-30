# Monitoring MegaRepo with Prometheus and Grafana

MegaRepo exposes metrics via a Prometheus-compatible endpoint at `/actuator/prometheus`.
This endpoint requires authentication (same as `/actuator/metrics`).

## Prometheus Scrape Configuration

Add the following job to your `prometheus.yml`:

```yaml
scrape_configs:
  - job_name: 'megarepo'
    scrape_interval: 15s
    metrics_path: /actuator/prometheus
    basic_auth:
      username: admin
      password: <your-admin-password>
    static_configs:
      - targets: ['megarepo-host:8080']
        labels:
          instance: 'production'
```

If MegaRepo runs behind a reverse proxy with TLS:

```yaml
scrape_configs:
  - job_name: 'megarepo'
    scheme: https
    scrape_interval: 15s
    metrics_path: /actuator/prometheus
    basic_auth:
      username: admin
      password: <your-admin-password>
    static_configs:
      - targets: ['megarepo.example.com:443']
```

## Key Metrics

### Custom MegaRepo Metrics

| Metric | Type | Description |
|--------|------|-------------|
| `megarepo_repositories_count` | Gauge | Number of configured repositories |
| `megarepo_components_count` | Gauge | Total number of components across all repositories |
| `megarepo_storage_bytes` | Gauge | Total storage used by all assets (bytes) |
| `megarepo_users_active_count` | Gauge | Number of active user accounts |
| `megarepo_artifacts_downloads_total` | Counter | Files sent to clients |
| `megarepo_artifacts_uploads_total` | Counter | Files received from clients |
| `megarepo_proxy_cache_hits_total` | Counter | Requests to a proxy repository answered from its cache |
| `megarepo_proxy_cache_misses_total` | Counter | Files a proxy repository fetched from upstream, because they were not cached or had expired |
| `megarepo_proxy_upstream_unavailable` | Gauge | By `repository`: 1 while requests skip the upstream of a proxy repository because it cannot be reached |
| `megarepo_proxy_upstream_slow` | Gauge | By `repository`: 1 while groups ask the upstream only for what none of their other members has, because it took too long to answer |
| `megarepo_proxy_upstream_skipped_total` | Counter | By `repository`: requests that did not go to an unreachable upstream |

The counters start at 0 with every start of the application, and each instance counts its
own requests. `megarepo_components_count` and `megarepo_storage_bytes` come from the database. With
several hundred thousand files they can be up to a minute old, because counting them takes time.

- **Files, not packages.** A Maven artifact is several files (JAR, POM, checksums,
  `maven-metadata.xml`), a Docker image is its manifests and layers. Every one of them
  counts, package indexes included. `HEAD` requests do not count as downloads.
- **Hits and misses** are counted per proxy repository that was asked, also when a group
  asked it. A file the upstream does not have is neither, and so is an expired copy that is
  served because the upstream cannot be reached.

The upstream metrics of a repository appear with the first request to its upstream.

### JVM and Spring Boot Metrics (auto-provided)

| Metric | Description |
|--------|-------------|
| `jvm_memory_used_bytes` | JVM memory usage by area |
| `jvm_threads_live_threads` | Current live thread count |
| `hikaricp_connections_active` | Active database connections |
| `hikaricp_connections_idle` | Idle database connections |
| `http_server_requests_seconds_*` | HTTP request duration (count, sum and maximum; buckets see below) |
| `process_cpu_usage` | Process CPU usage |
| `disk_free_bytes`, `disk_total_bytes` | Free and total disk space, by `path` |

The panel "HTTP Request Duration (p95)" and the alert `MegaRepoSlowResponses` below need
`http_server_requests_seconds_bucket`. These histogram buckets are off by default, because
they add about 70 series per endpoint and status. Switch them on with the environment variable
`MANAGEMENT_METRICS_DISTRIBUTION_PERCENTILESHISTOGRAM_HTTP_SERVER_REQUESTS=true`.

The disk metrics are about the working directory of the application. In a container that is not
the volume with the artifacts, so tell MegaRepo to watch that for the alert `MegaRepoStorageHigh`:
`MANAGEMENT_METRICS_SYSTEM_DISKSPACE_PATHS=/opt/megarepo/data`. Blob stores in S3 are not covered.

## Grafana Dashboard

Import the JSON below via Grafana > Dashboards > Import > Paste JSON.

```json
{
  "annotations": { "list": [] },
  "editable": true,
  "fiscalYearStartMonth": 0,
  "graphTooltip": 1,
  "id": null,
  "links": [],
  "panels": [
    {
      "title": "Repositories",
      "type": "stat",
      "gridPos": { "h": 4, "w": 4, "x": 0, "y": 0 },
      "targets": [
        { "expr": "megarepo_repositories_count", "legendFormat": "Repositories" }
      ],
      "fieldConfig": {
        "defaults": { "thresholds": { "steps": [{ "color": "blue", "value": null }] } }
      }
    },
    {
      "title": "Components",
      "type": "stat",
      "gridPos": { "h": 4, "w": 4, "x": 4, "y": 0 },
      "targets": [
        { "expr": "megarepo_components_count", "legendFormat": "Components" }
      ],
      "fieldConfig": {
        "defaults": { "thresholds": { "steps": [{ "color": "blue", "value": null }] } }
      }
    },
    {
      "title": "Storage Used",
      "type": "stat",
      "gridPos": { "h": 4, "w": 4, "x": 8, "y": 0 },
      "targets": [
        { "expr": "megarepo_storage_bytes", "legendFormat": "Bytes" }
      ],
      "fieldConfig": {
        "defaults": {
          "unit": "bytes",
          "thresholds": { "steps": [{ "color": "green", "value": null }, { "color": "red", "value": 8e10 }] }
        }
      }
    },
    {
      "title": "Active Users",
      "type": "stat",
      "gridPos": { "h": 4, "w": 4, "x": 12, "y": 0 },
      "targets": [
        { "expr": "megarepo_users_active_count", "legendFormat": "Users" }
      ],
      "fieldConfig": {
        "defaults": { "thresholds": { "steps": [{ "color": "blue", "value": null }] } }
      }
    },
    {
      "title": "Artifact Downloads / min",
      "type": "timeseries",
      "gridPos": { "h": 8, "w": 12, "x": 0, "y": 4 },
      "targets": [
        { "expr": "rate(megarepo_artifacts_downloads_total[5m]) * 60", "legendFormat": "Downloads/min" }
      ]
    },
    {
      "title": "Artifact Uploads / min",
      "type": "timeseries",
      "gridPos": { "h": 8, "w": 12, "x": 12, "y": 4 },
      "targets": [
        { "expr": "rate(megarepo_artifacts_uploads_total[5m]) * 60", "legendFormat": "Uploads/min" }
      ]
    },
    {
      "title": "Proxy Cache Hit Ratio",
      "type": "timeseries",
      "gridPos": { "h": 8, "w": 12, "x": 0, "y": 12 },
      "targets": [
        {
          "expr": "rate(megarepo_proxy_cache_hits_total[5m]) / (rate(megarepo_proxy_cache_hits_total[5m]) + rate(megarepo_proxy_cache_misses_total[5m]))",
          "legendFormat": "Cache Hit Ratio"
        }
      ],
      "fieldConfig": {
        "defaults": { "unit": "percentunit", "min": 0, "max": 1 }
      }
    },
    {
      "title": "HTTP Request Duration (p95)",
      "type": "timeseries",
      "gridPos": { "h": 8, "w": 12, "x": 12, "y": 12 },
      "targets": [
        {
          "expr": "histogram_quantile(0.95, sum(rate(http_server_requests_seconds_bucket[5m])) by (le))",
          "legendFormat": "p95 latency"
        }
      ],
      "fieldConfig": {
        "defaults": { "unit": "s" }
      }
    },
    {
      "title": "JVM Memory",
      "type": "timeseries",
      "gridPos": { "h": 8, "w": 12, "x": 0, "y": 20 },
      "targets": [
        { "expr": "jvm_memory_used_bytes{area=\"heap\"}", "legendFormat": "Heap Used" },
        { "expr": "jvm_memory_max_bytes{area=\"heap\"}", "legendFormat": "Heap Max" }
      ],
      "fieldConfig": {
        "defaults": { "unit": "bytes" }
      }
    },
    {
      "title": "Database Connections",
      "type": "timeseries",
      "gridPos": { "h": 8, "w": 12, "x": 12, "y": 20 },
      "targets": [
        { "expr": "hikaricp_connections_active{pool=\"MegaRepoPool\"}", "legendFormat": "Active" },
        { "expr": "hikaricp_connections_idle{pool=\"MegaRepoPool\"}", "legendFormat": "Idle" },
        { "expr": "hikaricp_connections_max{pool=\"MegaRepoPool\"}", "legendFormat": "Max" }
      ]
    }
  ],
  "schemaVersion": 39,
  "tags": ["megarepo"],
  "templating": { "list": [] },
  "time": { "from": "now-1h", "to": "now" },
  "title": "MegaRepo Overview",
  "uid": "megarepo-overview"
}
```

## Alert Rules

Add these to your Prometheus `alert.rules.yml` (or configure as Grafana alerts):

```yaml
groups:
  - name: megarepo
    rules:
      - alert: MegaRepoStorageHigh
        expr: disk_free_bytes{job="megarepo"} / disk_total_bytes{job="megarepo"} < 0.2
        for: 10m
        labels:
          severity: warning
        annotations:
          summary: "Less than 20% of the MegaRepo disk is free"
          description: "{{ $value | humanizePercentage }} of {{ $labels.path }} is free. Consider cleanup policies or expanding storage."

      - alert: MegaRepoHighErrorRate
        expr: |
          sum(rate(http_server_requests_seconds_count{status=~"5.."}[5m]))
          / sum(rate(http_server_requests_seconds_count[5m])) > 0.01
        for: 5m
        labels:
          severity: critical
        annotations:
          summary: "MegaRepo error rate above 1%"
          description: "HTTP 5xx error rate is {{ $value | humanizePercentage }} over the last 5 minutes."

      - alert: MegaRepoUpstreamUnavailable
        expr: megarepo_proxy_upstream_unavailable == 1
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "Upstream of {{ $labels.repository }} is unavailable"
          description: "Proxy repository {{ $labels.repository }} has been serving only cached artifacts for 5 minutes."

      - alert: MegaRepoSlowResponses
        expr: |
          histogram_quantile(0.95, sum(rate(http_server_requests_seconds_bucket[5m])) by (le)) > 5
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "MegaRepo p95 response time above 5s"
          description: "95th percentile response time is {{ $value }}s. Check database and blob store performance."

      - alert: MegaRepoDBConnectionPoolExhausted
        expr: hikaricp_connections_active{pool="MegaRepoPool"} >= hikaricp_connections_max{pool="MegaRepoPool"} - 2
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "MegaRepo DB connection pool nearly exhausted"
          description: "Only {{ $value }} connections remaining. Consider increasing maximum-pool-size."

      - alert: MegaRepoDown
        expr: up{job="megarepo"} == 0
        for: 1m
        labels:
          severity: critical
        annotations:
          summary: "MegaRepo instance is down"
          description: "Prometheus cannot reach MegaRepo at {{ $labels.instance }}."
```
