# ⚡ Chaos Engineering & Observability Lab

> **Ever wondered how a backend survives 500K to millions of orders a day when dependencies start failing?** Most systems look rock-solid on `localhost`—until Redis stalls, Postgres locks up, Kafka dies mid-checkout, or a live server crashes at peak flash-sale traffic.
>
> **`chaos-lab`** is where we broke our **Spring Boot 3** cluster on purpose—using **Nginx**, **Shopify Toxiproxy**, **k6**, **Prometheus**, and **Grafana**—to expose every cascading failure and engineer the system until it held **200+ req/s** with **zero oversells, zero duplicate orders, and zero dropped events**.
>
> 🌐 **Monorepo Ecosystem**: Part of the [Enterprise Polyglot Commerce & AI Control Center](../README.md) repository — battle-testing [Orders Service](../orders-service/README.md).

---

## Table of Contents

- [Architecture at a Glance](#-architecture-at-a-glance)
- [What It Proves & How the System Was Hardened](#-what-it-proves--how-the-system-was-hardened)
- [Verified Chaos Benchmarks](#-verified-chaos-benchmarks)
- [Prerequisites](#-prerequisites)
- [Quickstart: Fresh Clone to Running Cluster](#-quickstart-fresh-clone-to-running-cluster)
  - [Step 1: Start Base Messaging & Cache Infra (Redis & Kafka)](#step-1-start-base-messaging--cache-infra-redis--kafka)
  - [Step 2: Start the Chaos, Load-Balancer & Observability Stack](#step-2-start-the-chaos-load-balancer--observability-stack)
  - [Step 3: Initialize Toxiproxy Fault Proxies](#step-3-initialize-toxiproxy-fault-proxies)
  - [Step 4: Boot the `orders-service` Cluster Nodes](#step-4-boot-the-orders-service-cluster-nodes)
  - [Step 5: Open the Grafana Resilience HUD](#step-5-open-the-grafana-resilience-hud)
- [Grafana Dashboard Guide (`localhost:3000`)](#-grafana-dashboard-guide-localhost3000)
- [Load Testing & Chaos Playbooks](#-load-testing--chaos-playbooks)
  - [1. Traffic Blaster (`traffic-blaster.js`)](#1-traffic-blaster-traffic-blasterjs)
  - [2. Abuse, Rate-Limit & Double-Click Safety (`abuse-and-retry.js`)](#2-abuse-rate-limit--double-click-safety-abuse-and-retryjs)
  - [3. Mid-Load Fault Injection Recipes](#3-mid-load-fault-injection-recipes)
- [Chaos Controller Reference (`chaos.ps1`)](#-chaos-controller-reference-chaosps1)
- [Lab Layout](#-lab-layout)
- [Teardown](#-teardown)

---

## ⚡ Architecture at a Glance

```text
                                 [k6 Load Generators]
                     traffic-blaster.js   •   abuse-and-retry.js
                                          │
                                          ▼  HTTP (:8080)
                       ┌─────────────────────────────────────┐
                       │   Nginx L7 Load Balancer (:8080)    │
                       │  least_conn • max_fails=2 • no POST │
                       │         retry (strict HTTP)         │
                       └──────────┬───────────────┬──────────┘
                                  │               │
                    ┌─────────────▼───┐       ┌───▼─────────────┐
                    │ orders-service  │       │ orders-service  │
                    │  Node 1 (:8081) │       │  Node 2 (:8082) │
                    └────────┬────────┘       └────────┬────────┘
                             │                         │
          ┌──────────────────┴─────────┬───────────────┴──────────────────┐
          │                            │                                  │
          ▼  Metrics (/actuator)       ▼  TCP Chaos Injection             ▼  OutboxRelay
┌────────────────────┐     ┌──────────────────────────┐         ┌──────────────────────┐
│ Prometheus (:9090) │     │    Toxiproxy (:8474)     │         │ Apache Kafka (:9092) │
│  2s scrape + Redis │     │ :26379 ──► Redis (:6379) │         │   (order.created)    │
│  Exporter (:9121)  │     │ :25432 ──► PG    (:5432) │         └──────────────────────┘
└─────────┬──────────┘     └──────────────────────────┘
          │
          ▼
┌────────────────────┐
│   Grafana (:3000)  │
│   Resilience HUD   │
└────────────────────┘
```

<details>
<summary>📊 <b>View Interactive Mermaid Flowchart</b></summary>

```mermaid
flowchart TD
    k6["k6 Load Tests<br/>traffic-blaster.js / abuse-and-retry.js"] -->|"POST /api/orders (:8080)"| Nginx["Nginx L7 Load Balancer<br/>least_conn • max_fails=2, fail_timeout=5s"]

    Nginx -->|":8081"| Node1["orders-service (Node 1)<br/>Spring Boot 3 + Resilience4j"]
    Nginx -->|":8082"| Node2["orders-service (Node 2)<br/>Spring Boot 3 + Resilience4j"]

    Node1 -->|":26379 (Toxic)"| ToxiRedis["Toxiproxy: orders-redis"]
    Node2 -->|":26379 (Toxic)"| ToxiRedis
    ToxiRedis -->|":6379"| Redis[("Redis 7<br/>Lua Rate Limiter & Idempotency")]

    Node1 -->|":25432 (Toxic)"| ToxiPG["Toxiproxy: orders-postgres"]
    Node2 -->|":25432 (Toxic)"| ToxiPG
    ToxiPG -->|":5432"| PG[("PostgreSQL 16<br/>Orders, Stock & outbox_events")]

    Node1 -->|"OutboxRelay (SKIP_LOCKED)"| Kafka[("Apache Kafka :9092")]
    Node2 -->|"OutboxRelay (SKIP_LOCKED)"| Kafka

    Prom["Prometheus (:9090)<br/>2s Scrape Interval"] -->|"/actuator/prometheus"| Node1
    Prom -->|"/actuator/prometheus"| Node2
    Prom -->|":9121"| RedisExp["Redis Exporter"]
    Grafana["Grafana (:3000)<br/>Chaos Resilience HUD"] --> Prom
```

</details>

---

## 🎯 What It Proves & How the System Was Hardened

Rather than treating observability as passive monitoring, every experiment in this lab uncovered a real bottleneck and verified its architectural fix under live load:

- **Circuit-Broken Redis Fail-Open (`RedisResilienceGuard` + Resilience4j)**:
  A `200ms` Redis timeout paired with a count-based Resilience4j circuit breaker (`10s` open window after slow/failed calls) bypasses degraded Redis in `< 1ms` instead of stalling Tomcat's worker thread pool across sequential cache calls.
- **Database-Backed Idempotency Fallback (`OrderPersistenceService`)**:
  When Redis fails open or skips during an outage, PostgreSQL enforces `UNIQUE (idempotency_key)` (`uk_orders_idempotency_key`), resolving concurrent double-clicks cleanly with zero duplicate orders.
- **Transactional Outbox with Competing Consumers (`OutboxRelay`)**:
  Orders and `outbox_events` commit atomically inside the same PostgreSQL transaction. Both nodes poll concurrently using `FOR UPDATE SKIP LOCKED` (`batch-size: 50`, exponential backoff capped at `30s`, stale lock reclaim at `60s`) so **zero events are lost** during Kafka outages or node crashes.
- **Contention-Free Atomic SQL Stock Reservation**:
  Replaced in-memory `@Version` optimistic retries with deterministic, product-ID-sorted conditional SQL decrements (`decrementStockIfAvailable`), eliminating hot-SKU `409 Conflict` storms while preventing deadlocks and overselling.
- **Fail-Fast DB Pool & Strict L7 Failover**:
  HikariCP (`maximum-pool-size: 30`, `connection-timeout: 1500ms`, `@Transactional(timeout = 3)`) bounds database tail latency, while Nginx (`least_conn`, `max_fails=2`, `fail_timeout=5s`, no `POST` replay) isolates dead nodes without risking duplicate writes.

---

## 💥 Verified Chaos Benchmarks

All results below were captured live against `orders-service` using `k6`, Toxiproxy, Prometheus, and Grafana (full logs and iteration notes in [Notes.md](./Notes.md)):

| Scenario | Fault / Load Profile | Before Fix | After Hardening | Verified Outcome |
|---|---|---|---|---|
| **1. Capacity Baseline** | `traffic-blaster.js` (`5 → 100` VUs) | `107.9 req/s`, `1.16 s` p95 *(10 DB conns)* | **`245.9 req/s`**, **`223.4 ms` p95** *(30 DB conns)* | Passed `< 500ms` SLO, `0` `500`s |
| **2a. Slow Redis** | `choke-redis 500` (`500ms` lag mid-load) | `20.15 req/s` (`-92%`), `4.84 s` p95, `88%` failed | **`158.9 req/s`**, `641.99 ms` p95, `7,237` `201`s | **`0` timeouts, `0` `500`s** |
| **2b. Dead Redis** | `cut-redis` → `restore-redis` mid-load | Unbounded timeouts / risk of dupes | **`55.9 req/s`**, `2,169` `201`s, `0` `500`s | Auto-healed (`open → half_open → closed`) |
| **3. Slow PostgreSQL** | `choke-db 1000` (`1,000ms` lag) → `heal-db` | `19.75 req/s`, `5 s` p95 (`1,282` timeouts) | **`62.82 req/s`**, `1.68 s` p95 (`96.76 ms` med) | Bounded fail-fast; self-healed in `< 1s` |
| **4. Abuse & Retries** | `abuse-and-retry.js` (`spammer` + `buyers` + `burst`) | `159` stock `409`s on normal buyers (`3,137` `201`s) | `4,883` `429`s, `3,704` buyer `201`s, **`0` `409`s** | **`0` duplicate orders**, `8,655/8,655` checks passed |
| **5. Kafka Broker Outage** | `docker stop orders-kafka` (~2m) → `start` | Events buffered in RAM only (loss risk) | `82.1 req/s`, `2,440` rows queued in `outbox_events` | **`4,367 / 4,367` `SENT` (`100%` delivered)** |
| **6. 2-Node Kill (`:8082`)** | Hard-kill Node B mid-surge (`60 → 100` VUs) | Single point of failure | **`213.20 req/s`**, `237.58 ms` p95, `0.07%` `502`s (`19/26,490`) | Node A absorbed 100%; `28,763 / 28,763` events `SENT` |
| **6b. Hot-SKU SQL Fix** | 2 nodes + Redis active (`traffic-blaster.js`) | `2,076` flash-sale `409`s (`~7.8%`) | **`201.20 req/s`**, `266.92 ms` p95, **`0` `409`s** (`-100%`) | `22,722` `201`s (`~50/50` split), `0` `5xx` |

---

## ✅ Prerequisites

* **Docker Desktop** installed and running (`Engine running`)
* **Java 17+** (for the `orders-service` Gradle wrapper)
* **k6** installed for load testing:
  ```powershell
  winget install k6 --source winget
  ```

---

## 🚀 Quickstart: Fresh Clone to Running Cluster

### Step 1: Start Base Messaging & Cache Infra (Redis & Kafka)
From the repository root, start the shared infrastructure defined in `orders-service`:
```powershell
cd orders-service
docker compose up -d
cd ..
```
This starts **Redis** (`:6379`), **Kafka** (`:9092`), and **Kafka UI** (`:8090`).

### Step 2: Start the Chaos, Load-Balancer & Observability Stack
```powershell
cd chaos-lab
docker compose up -d
```
This provisions:
* **Nginx Load Balancer** at `http://localhost:8080` (routes to `:8081` & `:8082`)
* **Grafana** at `http://localhost:3000` (User: `admin`, Pass: `admin`)
* **Prometheus** at `http://localhost:9090` (`2s` scrape interval)
* **Toxiproxy** API at `http://localhost:8474` (Redis proxy `:26379`, Postgres proxy `:25432`)
* **Redis Exporter** at `http://localhost:9121`
* **PostgreSQL 16** (`ecommerce_system`) at `localhost:5432`

### Step 3: Initialize Toxiproxy Fault Proxies
Register the `orders-redis` (`:26379 -> :6379`) and `orders-postgres` (`:25432 -> :5432`) proxies:
```powershell
.\scripts\init-toxiproxy.ps1
cd ..
```

### Step 4: Boot the `orders-service` Cluster Nodes
Launch two stateless nodes from the repository root pointing through Toxiproxy (`REDIS_PORT=26379`, `DB_PORT=25432`):

**Terminal A — Node 1 (`:8081`):**
```powershell
$env:SERVER_PORT=8081
$env:REDIS_PORT=26379
$env:DB_PORT=25432
.\gradlew.bat :orders-service:bootRun
```

**Terminal B — Node 2 (`:8082`):** *(start after Node 1 finishes compiling)*
```powershell
$env:SERVER_PORT=8082
$env:REDIS_PORT=26379
$env:DB_PORT=25432
.\gradlew.bat :orders-service:bootRun
```
> 💡 **Single-node quick test:** You can run just Node 1 (`:8081`); Nginx passively marks `:8082` down after `max_fails=2` and routes all traffic to `:8081`.
>
> Verify endpoints: Nginx health at [http://localhost:8080/nginx-health](http://localhost:8080/nginx-health), Prometheus metrics at [http://localhost:8081/actuator/prometheus](http://localhost:8081/actuator/prometheus), and Prometheus targets at [http://localhost:9090/targets](http://localhost:9090/targets).

### Step 5: Open the Grafana Resilience HUD
Open [http://localhost:3000](http://localhost:3000) (`admin` / `admin`). The **Chaos Engineering Lab — Resilience & Observability** dashboard loads automatically as the home dashboard.

---

## 📊 Grafana Dashboard Guide (`localhost:3000`)

| Dashboard Row | Panels | What to Watch |
|---|---|---|
| **⚡ Key System Health Indicators** | **Throughput (RPS) · p99 Response Latency · Tomcat Busy Threads · Redis Memory** | Live RPS, tail latency (`< 500ms` SLO), busy Tomcat worker threads, and Redis memory footprint. |
| **📈 Traffic, Latency & Error Cascade** | **HTTP Latency Distribution (`p50`/`p95`/`p99`) · HTTP Response Status Codes** | Latency shifts under fault injection alongside `201` Created vs `429` Throttle vs `5xx` Timeout/Bad Gateway rates. |
| **🗄️ Infrastructure Bottleneck Gauges** | **HikariCP Connection Pool (`Max: 30 / node`) · Redis Commands/Sec & Connected Clients** | Active vs pending DB connections (`Pending > 0` signals pool contention) and Redis throughput/circuit-breaker bypasses. |
| **🔀 Multi-Instance Load Balancing & Failover** | **Throughput per App Node · App Nodes UP / DOWN · Outbox Publish Rate & Pending Rows** | Live traffic split across `node-1` & `node-2`, instant `1 → 0` node drop on crash, and `outbox_events` backlog drain. |

---

## 🧪 Load Testing & Chaos Playbooks

### 1. Traffic Blaster (`traffic-blaster.js`)
Ramps concurrent shoppers (`5 → 15 → 60 → 100 → 10` VUs over 2 minutes) against `http://localhost:8080/api/orders` with unique idempotency keys, `90%` unique client IPs, and `10%` shared IP (`10.0.0.99`) so rate-limit enforcement remains visible on Grafana:
```powershell
.\chaos-lab\scripts\chaos.ps1 reset
k6 run chaos-lab\load-tests\traffic-blaster.js
```

### 2. Abuse, Rate-Limit & Double-Click Safety (`abuse-and-retry.js`)
Runs 3 simultaneous `60s` scenarios with strict automated threshold assertions (`normal_5xx==0`, `normal_429==0`, `retry_duplicate_bug==0`, `spammer_429>50`):
- **`spammer_ip` (5 VUs):** Hammers `10.99.99.99` to verify `429` throttling after `10 req / 60s`.
- **`normal_buyers` (10 VUs):** Unique IPs buying continuously with zero collateral `429`/`5xx` impact.
- **`double_click_retries` (1 VU):** Fires 5 concurrent identical `POST`s + 1 sequential retry per `idempotencyKey`, asserting **exactly 1 unique `orderId`** is ever created.
```powershell
k6 run chaos-lab\load-tests\abuse-and-retry.js
```

### 3. Mid-Load Fault Injection Recipes
Start `traffic-blaster.js` in Terminal 1, wait ~15–20s for steady traffic, then trigger any fault in Terminal 2:

```powershell
# A) Slow Redis (500ms latency -> trips Resilience4j circuit breaker) -> Heal
.\chaos-lab\scripts\chaos.ps1 choke-redis 500
.\chaos-lab\scripts\chaos.ps1 heal-redis

# B) Total Redis Outage (TCP cutout -> DB idempotency fallback) -> Restore
.\chaos-lab\scripts\chaos.ps1 cut-redis
.\chaos-lab\scripts\chaos.ps1 restore-redis

# C) Slow PostgreSQL (1,000ms latency -> HikariCP 1500ms fail-fast) -> Heal
.\chaos-lab\scripts\chaos.ps1 choke-db 1000
.\chaos-lab\scripts\chaos.ps1 heal-db

# D) Kafka Broker Outage (Outbox buffers in Postgres -> drains 100% on restart)
docker stop orders-kafka
docker start orders-kafka

# E) Hard-Kill Node 2 (:8082) Mid-Surge (Nginx failover + competing-consumer outbox drain)
$p = (Get-NetTCPConnection -LocalPort 8082 -State Listen | Select-Object -First 1).OwningProcess
Stop-Process -Id $p -Force
```

---

## 📋 Chaos Controller Reference (`chaos.ps1`)

| Command | Action |
|---|---|
| `.\chaos-lab\scripts\chaos.ps1 status` | Inspect active Toxiproxy proxies (`orders-redis`, `orders-postgres`) and injected toxics. |
| `.\chaos-lab\scripts\chaos.ps1 choke-redis [latencyMs]` | Inject downstream latency (`+- 10%` jitter, default `500ms`) into Redis (`:26379`). |
| `.\chaos-lab\scripts\chaos.ps1 heal-redis` | Remove latency toxic from Redis. |
| `.\chaos-lab\scripts\chaos.ps1 cut-redis` | Disable the Redis proxy (simulates TCP Connection Refused). |
| `.\chaos-lab\scripts\chaos.ps1 restore-redis` | Re-enable the Redis proxy. |
| `.\chaos-lab\scripts\chaos.ps1 choke-db [latencyMs]` | Inject downstream latency (`+- 100ms` jitter) into PostgreSQL (`:25432`). |
| `.\chaos-lab\scripts\chaos.ps1 heal-db` | Remove latency toxic from PostgreSQL. |
| `.\chaos-lab\scripts\chaos.ps1 reset` | Re-enable all proxies and clear all active toxics. |

---

## 📁 Lab Layout

```text
chaos-lab/
├── docker-compose.yml                              # Nginx, Prometheus, Grafana, Toxiproxy, Redis Exporter, PostgreSQL
├── Notes.md                                        # Detailed SLO targets, test plans, and raw experiment logs
├── nginx/
│   └── nginx.conf                                  # L7 least_conn LB (:8080 -> :8081/:8082) with strict POST semantics
├── prometheus/
│   └── prometheus.yml                              # 2s scrape config for both orders-service nodes & Redis exporter
├── grafana/
│   ├── dashboards/chaos-resilience-overview.json   # 4-row pre-provisioned SRE Resilience & Failover HUD
│   └── provisioning/                               # Auto-configured Prometheus datasource & home dashboard
├── load-tests/
│   ├── traffic-blaster.js                          # Ramping flash-sale checkout generator (5 → 100 VUs)
│   └── abuse-and-retry.js                          # Concurrent spammer, normal-buyer & double-click retry suite
└── scripts/
    ├── init-toxiproxy.ps1                          # Registers orders-redis (:26379) & orders-postgres (:25432) proxies
    └── chaos.ps1                                   # Interactive CLI wrapper around Toxiproxy HTTP API (:8474)
```

---

## 🧹 Teardown

Stop all Chaos Lab and Orders Service infrastructure containers cleanly:
```powershell
cd chaos-lab; docker compose down
cd ..\orders-service; docker compose down
```
