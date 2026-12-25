# MinecraftMetrics

One plugin jar for:

- **Servers:** Spigot and Paper from 1.8.8 to the latest version, and forks such as PandaSpigot.
- **Proxies:** BungeeCord, Waterfall, FlameCord, and Velocity 3.1.1 or newer.

It sends:

- **Profiles** to **Grafana Pyroscope**: CPU, memory allocation, objects still alive and lock contention, down to the
  method.
- **Metrics** to **Grafana Mimir**, Prometheus or Grafana Cloud, over OTLP: heap down to the class, garbage collection,
  threads, TPS, tick times, players, chunks, entities and the machine itself.
- **Text** to **Grafana Loki**: incident reports when something freezes, deadlocks, loops forever or crashes, what single
  slow ticks were doing, and the server log.

It only makes outgoing connections. No port is opened and nothing has to reach the server.

## The dashboard

These are from `grafana/dashboard.json`, with local test servers, simulated players and faults caused on purpose. The red
areas are incidents.

![TPS, tick time, players, entities, incidents and slow ticks of a server](docs/screenshots/server.png)

**Heap**, down to the class:

![Heap use over time and the classes that fill it](docs/screenshots/heap.png)

**Incidents**, with the likely plugin:

![Log lines of a stuck main thread and a blocked thread](docs/screenshots/incidents.png)

**CPU profile**, down to the method:

![Table and flame graph of CPU time by method](docs/screenshots/profile.png)

**On a proxy**, players and problems per server behind it:

![Network thread delay, players per backend and backend problems](docs/screenshots/proxy.png)

## Install

1. Build with `./gradlew build` (needs a JDK 21+), or use a jar you already have.
2. Copy `build/libs/minecraft-metrics-1.1.0.jar` to the server's or proxy's `plugins` folder and start the server once.
3. Fill in the URLs in `plugins/MinecraftMetrics/config.yml` (Velocity: `plugins/minecraftmetrics/config.yml`) and
   restart. An empty URL turns that part off.

`config.yml` has the same format everywhere. Settings that make no sense on a proxy, such as `slow-tick-millis`, are
ignored there.

| | Grafana Cloud | Self-hosted |
|---|---|---|
| `metrics.url` | `https://otlp-gateway-prod-<region>.grafana.net/otlp/v1/metrics` | Mimir: `http://mimir:8080/otlp/v1/metrics`<br>Prometheus 3: `http://prometheus:9090/api/v1/otlp/v1/metrics` |
| `loki.url` | `https://logs-prod-<nnn>.grafana.net/loki/api/v1/push` | `http://loki:3100/loki/api/v1/push` |
| `pyroscope.url` | `https://profiles-prod-<nnn>.grafana.net` | `http://pyroscope:4040` |

Prometheus must run with `--web.enable-otlp-receiver`. For Grafana Cloud, `username` is the instance ID (different for
each of the three) and `password` an access policy token. The other settings are explained in `config.yml`.

For the dashboard, import `grafana/dashboard.json` in Grafana (Dashboards > New > Import) and pick the three data sources
at the top.

Give each server its own `service-name` or `instance`. If a backend is down, the plugin logs it once and keeps trying.

`grafana/alerts.yml` has alert rules: server or proxy stopped reporting, server frozen, new incident, a server
behind a proxy is down, low TPS and heap almost full.

## On a proxy

- **The command is `/minecraftmetricsproxy dump` and `heap`**, with the same permission `minecraftmetrics.admin`. The
  console always has it. It has its own name because a proxy command hides the one of the servers behind it, so
  `/minecraftmetrics` still reaches the server the player is on.
- **No ticks:** a proxy has no main thread, so it sends no `minecraft_tps`, `minecraft_tick_*`, `minecraft_ticks_total`,
  `minecraft_time_since_last_tick_seconds`, `minecraft_slow_ticks_total` or `minecraft_world_*`, and there are no
  `main-thread-stuck` incidents. Everything else is watched as on a server.
- **To list servers and proxies together**, use `minecraft_players_online`. The label `minecraft_platform` on
  `target_info` tells them apart.
- **Backends are asked for their server list entry** with every push, to know whether they are up. They count that in
  their own `minecraft_events_ping_total`. Turn it off with `metrics.backend-ping: false`.

## When the server freezes or lags

A watchdog checks every second and saves the evidence while the problem is still going on:

| Kind | Noticed when |
|---|---|
| `main-thread-stuck` | No tick for 5 seconds. Not on proxies |
| `netty-stuck` | A network thread does not respond for 5 seconds. TPS can still be 20 while players time out |
| `deadlock` | Any threads wait for each other forever |
| `thread-blocked` | Any thread waits over 5 seconds for one lock |
| `thread-busy` | Any thread uses a full CPU core for over 30 seconds. Generating many chunks can also cause this |
| `process-paused` | Everything stood still for over 5 seconds, such as a long garbage collection |
| `crash` | At the next start: the last run did not end normally |

Each incident is sent to Loki and is also a folder in `plugins/MinecraftMetrics/incidents`:

- `summary.txt`: start here. What was stuck, which lock it waited for, which thread holds it and the likely plugin.
- `threads-1.txt` to `threads-3.txt`: every thread, one second apart. What is the same in all three is really stuck.
- `recording.jfr`: up to 5 minutes before the incident. Grafana cannot show these, so they stay on the server. Open it with [JDK Mission Control](https://jdk.java.net/jmc/).

Problems within a minute of each other go in the same folder. The same kind is saved at most once per 10 minutes, but
always logged and counted. The newest 10 folders are kept. `/minecraftmetrics dump` saves one right away.
Do not share recordings publicly: they contain the server's environment variables and start command.

After a crash, `summary.txt` has the last sign of life, the headline of each crash report and the last 300 log lines.
Minecraft's crash report and Java's `hs_err_pid*.log` and `.jfr` recording are copied next to it. No report at all usually means that the
server was killed from outside, often because the machine or container ran out of memory.

**Slow ticks:** when a tick takes over 250 ms (`incidents.slow-tick-millis`), `slow-ticks.txt` and Loki get what the main
thread was doing, as percentages per method and plugin. At most one per minute; `minecraft_slow_ticks_total` counts all.

What cannot be sent stays on disk and is sent later, also after a restart. The log lines of a clean shutdown's very last
moment, and log lines written while Loki was down before a crash, are the exception: only the last 300 are sent.

In Loki everything has the labels `service_name`, `instance` and `source`: `incident`, `incident-details` (threads and
crash reports), `slow-tick` or `server-log`. The server log contains chat, commands and IP addresses of players; turn it
off with `loki.server-log: false`.

A thread that waits quietly for something other than a lock, such as a database reply, looks just like an idle one. It
is noticed only if it is the main thread or a network thread.

## Finding what fills the heap

- **Which classes:** every 30 minutes the plugin counts objects and bytes per class (like spark's `heapsummary`) and
  sends the 50 largest. `/minecraftmetrics heap` does it at once (permission `minecraftmetrics.admin`, default op).
  Counting freezes the server briefly: 25 to 100 ms on small test servers, roughly 25 to 200 ms per GB of used heap.
  Change or turn off the interval with `metrics.heap-classes.interval-minutes`. Garbage not yet collected is included.
- **Which code creates garbage:** the memory allocation flame graph.
- **Which code created what is still in memory:** the "objects still alive" flame graph (Java 11+), for memory leaks.
- **Is there a leak at all:** `jvm_memory_used_after_last_gc_bytes` that keeps rising.

## Metrics

Names as they appear in Prometheus. All have `job` (the `service-name`) and `instance` labels.

| Metric | Labels | |
|---|---|---|
| `minecraft_tps` | | Average since the previous push |
| `minecraft_ticks_total` | | |
| `minecraft_tick_duration_seconds` | | Histogram of every tick |
| `minecraft_time_since_last_tick_seconds` | | Grows while the main thread hangs |
| `minecraft_incidents_total` | `kind` | Also on proxies, like everything below unless noted |
| `minecraft_slow_ticks_total` | | Not on proxies |
| `minecraft_network_delay_max_seconds` | | Slowest response of a network thread since the previous push |
| `minecraft_players_online`, `minecraft_players_max` | | On a proxy: players on that proxy. Maximum on BungeeCord: `player_limit`, or `max_players` of the first listener if there is no limit |
| `minecraft_player_ping_average_milliseconds`, `minecraft_player_ping_max_milliseconds` | | Only while players are online |
| `minecraft_events_{login,join,quit,chat,ping}_total` | | `login` counts attempts, `ping` server-list pings |
| `minecraft_plugins` | | On BungeeCord including its own modules |
| `minecraft_backend_players` | `backend` | Proxies only, as are the next five. Players on each server behind the proxy |
| `minecraft_backend_up` | `backend` | 1 if it answered the last ping, 0 if not |
| `minecraft_backend_ping_milliseconds` | `backend` | How long that took, including connecting. Only while it is up |
| `minecraft_backend_connects_total` | `backend` | Players who got onto it |
| `minecraft_backend_connect_failures_total` | `backend` | Players who could not: unreachable, full, whitelisted... |
| `minecraft_backend_kicks_total` | `backend` | Players it kicked while they were on it |
| `minecraft_world_players` | `world` | Not on proxies, as are the next three |
| `minecraft_world_chunks` | `world` | Loaded chunks |
| `minecraft_world_entities` | `world`, `type` | |
| `minecraft_world_tile_entities` | `world` | Paper only |
| `jvm_heap_used_bytes`, `_committed_bytes`, `_limit_bytes` | | Whole heap |
| `jvm_heap_class_used_bytes`, `jvm_heap_class_instances` | `class` | Largest classes and `(other)` |
| `jvm_heap_class_scan_duration_seconds` | | How long the last count froze the server |
| `jvm_memory_used_bytes`, `_committed_bytes`, `_limit_bytes`, `_used_after_last_gc_bytes` | `jvm_memory_type`, `jvm_memory_pool_name` | Per memory pool |
| `jvm_gc_duration_seconds` | `jvm_gc_name`, `jvm_gc_action`, `jvm_gc_cause` | Histogram |
| `jvm_gc_freed_bytes_total` | | |
| `jvm_buffer_memory_used_bytes`, `jvm_buffer_count` | `jvm_buffer_pool_name` | Direct memory |
| `jvm_thread_count` | `jvm_thread_state` | |
| `jvm_thread_cpu_time_seconds_total` | `thread` | Numbers in names become `*`, so pools are one series |
| `jvm_thread_daemon`, `jvm_thread_peak`, `jvm_thread_started_total` | | |
| `jvm_cpu_recent_utilization_ratio` | | Share of the whole machine |
| `jvm_cpu_time_seconds_total`, `jvm_cpu_count`, `jvm_class_count` | | |
| `process_memory_usage_bytes` | | All memory of the process, not only the heap. Linux only |
| `process_uptime_seconds`, `process_open_file_descriptors` | | |
| `system_cpu_utilization_ratio`, `system_load_average` | | Whole machine |
| `system_memory_available_bytes`, `_limit_bytes` | | Of the container if it has a memory limit, otherwise of the whole machine. The disk cache counts as available |
| `system_disk_available_bytes`, `_limit_bytes` | | Whole machine |

Useful queries:

```promql
# Heap in use, percent
100 * jvm_heap_used_bytes / jvm_heap_limit_bytes

# 95th percentile tick time (above 0.05 s the server lags)
histogram_quantile(0.95, sum by (le, instance) (rate(minecraft_tick_duration_seconds_bucket[5m])))

# Share of time spent in garbage collection
sum by (instance) (rate(jvm_gc_duration_seconds_sum[5m]))
```

`target_info` has the labels `minecraft_platform` (`bukkit`, `bungeecord` or `velocity`; Waterfall and FlameCord are
`bungeecord`), `minecraft_server` (name and version of the software), `java_version` and, not on proxies,
`minecraft_version`. In Pyroscope the labels are `minecraft_platform` and `minecraft_version`.

## Limits

- **Windows:** no profiling, because Pyroscope's profiler only supports Linux and macOS. Metrics do not depend on it.
- **Java 8:** allocation profiling needs a JVM with debug symbols. Eclipse Temurin has them; on Debian and Ubuntu install
  `openjdk-8-dbg`. Without them the plugin says so and continues with CPU and lock profiles.
- **Class names:** Spigot, and Paper before 1.20.5, use obfuscated or renamed Minecraft classes, so flame graphs and the
  class list show those names.
- **Empty servers:** a server that pauses when empty (`pause-when-empty-seconds`, 1.21.2+) still reports 20 TPS, but no
  tick durations.
- **BungeeCord** does not tell plugins when connecting to a backend fails, so the plugin works it out. A failure without a
  fallback server can be counted up to 35 seconds late. BungeeCord itself (not Waterfall or FlameCord) also keeps one
  log across restarts, so the log of a crash includes the first lines after it, and Loki gets the log from the moment
  the plugin was first started.
- **Folia** is not supported.
- Do not also run Pyroscope as a `-javaagent`.

## Source code

`src/main` is the same on every platform and cannot use classes of any of them. `src/bukkit`, `src/bungee` and
`src/velocity` are thin adapters that implement `Platform`. They are compiled separately, so they cannot use each other's
classes by accident, and go in one jar with `plugin.yml`, `bungee.yml` and `velocity-plugin.json`.
