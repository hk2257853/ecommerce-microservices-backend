# Enterprise Polyglot Commerce & AI Control Center

> A production-grade distributed microservices monorepo combining **Java / Spring Boot 3** (transactional e-commerce, Redis caching, Kafka event streaming) and a **Python FastAPI GenAI Platform** (LiteLLM gateway, LangGraph agents, 4-stage Hybrid RAG, Human-in-the-Loop governance), all orchestrated from a unified **React + Vite Mission Control UI**.
>
> 🌐 **Polyglot Ecosystem Repositories**:
> - ☕ **Commerce Core & Control Center**: [`ecommerce-microservices-backend`](https://github.com/hk2257853/ecommerce-microservices-backend) *(this repository)*
> - 🤖 **Standalone AI Platform**: [`genai-service-platform`](https://github.com/hk2257853/genai-service-platform) *(FastAPI + LangGraph + LiteLLM)*

---

## 🎬 NexusOps Studio Showcase Walkthrough

https://github.com/user-attachments/assets/e2881fdd-4972-496e-8b15-c4de6a8b7ab5

> 🎥 **2-Minute Walkthrough** — *A comprehensive tour of NexusOps Studio highlighting Java Spring Boot commerce transactions, Redis Lua rate limiting, Kafka event feeds, and Python FastAPI GenAI pipelines.*

---

## ⚡ Architecture at a Glance

```text
┌──────────────────────────────────────────────────────────────────────────────────────────────────┐
│                             Control Center UI (React 18 + Vite + Tailwind)                       │
│                        [Live Proxy Mode]   •   [Simulated In-Memory Sandbox]                     │
└────────────────────────────────────┬──────────────────────────────────┬──────────────────────────┘
                                     │ /orders-api                      │ /ai-api
                                     │                                  │
         ┌───────────────────────────┴──────────┐   ┌───────────────────┴──────────────────────────┐
         │       Java Commerce Microservices    │   │         FastAPI AI Service Platform          │
         │                                      │   │                                              │
         │  ┌────────────────────────────────┐  │   │  ┌────────────────────────────────────────┐  │
         │  │ orders-service (Spring Boot 3) │  │   │  │   LLM Gateway (TPM + Semantic Cache)   │  │
         │  └───────────────┬────────────────┘  │   │  └───────────────────┬────────────────────┘  │
         │                  │                   │   │                      │                       │
         │                  ▼                   │   │                      ▼                       │
         │  ┌────────────────────────────────┐  │   │  ┌────────────────────────────────────────┐  │
         │  │ Redis Lua Rate Limiter (10r/m) │  │   │  │  Hybrid RAG (BM25 + Dense + Rerank)    │  │
         │  └───────────────┬────────────────┘  │   │  └───────────────────┬────────────────────┘  │
         │                  │                   │   │                      │                       │
         │                  ▼                   │   │                      ▼                       │
         │  ┌────────────────────────────────┐  │   │  ┌────────────────────────────────────────┐  │
         │  │   Redis 7 Product Cache        │  │   │  │ LangGraph Cyclic Agent & HITL Approval │  │
         │  └───────────────┬────────────────┘  │   │  └───────────────────┬────────────────────┘  │
         │                  │                   │   │                      │                       │
         │         ┌────────┴────────┐          │   │                      ▼                       │
         │         ▼                 ▼          │   │  ┌────────────────────────────────────────┐  │
         │  ┌─────────────┐   ┌──────────────┐  │   │  │  LiteLLM Router & LangSmith Tracing    │  │
         │  │ PostgreSQL  │   │ Apache Kafka │  │   │  └────────────────────────────────────────┘  │
         │  │ DB (Flyway) │   │ (Events Pub) │  │   │                                              │
         │  └─────────────┘   └──────┬───────┘  │   └──────────────────────────────────────────────┘
         │                           │          │
         │                           ▼          │
         │             ┌──────────────────────┐ │
         │             │ notification-service │ │
         │             │  (Kafka Consumer)    │ │
         │             └──────────────────────┘ │
         └──────────────────────────────────────┘
```

<details>
<summary>📊 <b>View Interactive Mermaid Flowchart</b></summary>

```mermaid
flowchart TD
    subgraph UI ["Control Center UI (React + Vite + Tailwind)"]
        Client["Dual-Mode Mission Control<br/>(Live Proxy / In-Memory Sandbox)"]
    end

    subgraph Commerce ["Java Commerce Microservices (Port 8080 / 8081)"]
        Orders["orders-service<br/>Spring Boot 3 + JPA + Flyway"]
        RateLimit["Rate Limiter<br/>Redis Lua Scripts (Atomic 10r/60s)"]
        Cache["Product Cache<br/>Redis @Cacheable"]
        KafkaPub["Order Event Publisher<br/>Kafka Producer"]
        KafkaSub["notification-service<br/>Kafka Consumer (Port 8081)"]
        DB[("PostgreSQL Database<br/>ecommerce_system")]
        Redis[("Redis 7 In-Memory<br/>Cache & Rate-Limit")]
        KafkaBroker[("Apache Kafka Message Broker<br/>order-created-events")]

        Orders --> RateLimit --> Cache --> DB
        Orders --> KafkaPub --> KafkaBroker --> KafkaSub
        Cache --> Redis
        RateLimit --> Redis
    end

    subgraph AIPlatform ["AI Service Platform (FastAPI - Port 8000)"]
        Gateway["LLM Gateway<br/>TPM Limiter + Semantic Cache + Fallback Router"]
        RAG["Hybrid RAG Pipeline<br/>BM25 + pgvector + RRF + Cross-Encoder"]
        Agent["Autonomous ReAct Agent<br/>LangGraph Cyclic State Machine"]
        HITL["Governance Workflow<br/>Policy Check + Human-in-the-Loop Interrupt"]
        LiteLLM["LiteLLM Multi-Model Engine<br/>Gemini / OpenAI / Anthropic"]
        LangSmith["Observability<br/>LangSmith Tracing + Cost Accounting"]

        Gateway --> LiteLLM
        RAG --> LiteLLM
        Agent --> LiteLLM
        HITL --> LiteLLM
        LiteLLM --> LangSmith
    end

    Client -->|"/orders-api"| Orders
    Client -->|"/ai-api"| Gateway
    Client -->|"/ai-api/api/v1/stream"| Gateway
```

</details>

---

## 🎯 What's Inside & Why It's Built This Way

### 1. Java / Spring Boot Microservices (`orders-service` & `notification-service`)
- **Atomic Concurrency & Idempotency**: Strict idempotency key checking (`SETNX` pattern), Flyway database version migrations, and optimistic locking on inventory.
- **Fail-Open Rate Limiting**: Redis Lua script-powered sliding/fixed window rate limiter filter that attaches `X-RateLimit-*` headers to every response and fails open if Redis is temporarily unreachable.
- **Event-Driven Decoupling**: Kafka publisher emits `OrderCreatedEvent` payloads asynchronously so payment and notification downstream consumers never block transactional checkout threads.

### 2. Python GenAI Service Platform (`AiProject`)
- **Production RAG with 4-Stage Fusion**: Dense semantic vector embeddings + Sparse BM25 keyword search, merged via Reciprocal Rank Fusion (RRF) and re-ranked with a Cross-Encoder neural model. Also includes a LlamaIndex metadata-filtering pipeline.
- **Cyclic LangGraph Agent**: ReAct state-machine agent with loop guards, dynamic tool calling (discount calculations, order tracking, service health), and multi-turn short-term memory checkpoints.
- **Human-in-the-Loop (HITL) Governance**: LangGraph interrupt/resume workflow with deterministic policy evaluation. High-risk actions (e.g. refunding over threshold) pause execution and await RBAC-authorized human reviewer approval (`manager`, `admin`, `support_agent`).
- **Resilience & Cost Gateway**:
  - **Semantic Caching**: In-memory cosine-similarity vector cache to eliminate redundant LLM calls and reduce latency by ~90%.
  - **Token-Per-Minute (TPM) Sliding Budget**: Prevents upstream provider quota exhaustion.
  - **Circuit Breakers**: LiteLLM fallback router with automatic model cooldowns and failover routing.
  - **Financial Observability**: Real-time USD cost tracking and LangSmith tracing.

### 3. Mission Control UI (`control-center-ui`)
- **Calm Studio Design System**: Clean light-first interface with soft dark mode toggle, zero neon eye-strain, and generous typography.
- **Dual-Mode Operation**:
  - **`live`**: Proxies requests directly to the live Spring Boot and FastAPI backend instances, with real-time SSE streaming for token-by-token generation and live TTFT (Time-to-First-Token) display.
  - **`sim`**: Standalone in-memory simulator that replicates rate limits, idempotency checks, Kafka feeds, RAG scoring, and LangGraph HITL approval flows without needing running infrastructure.

### 4. Breaking Things on Purpose: The Chaos Lab (`chaos-lab`)
> *Ever wondered how a backend actually survives **500K to millions of orders a day** when everything starts catching fire at once—Redis stalls, Postgres slows to a crawl, Kafka dies mid-checkout, or an app server crashes right in the middle of a flash sale?*
>
> **That’s what `chaos-lab` is built to prove.** Instead of hoping `orders-service` holds up in production, we threw **k6** flash-sale swarms, **Shopify Toxiproxy** network faults, and live `SIGKILL` node crashes at a 2-node **Nginx** cluster—watching every bottleneck bleed on **Prometheus + Grafana** and hardening the system until it refused to buckle:

- **Redis Meltdown → Zero Stalled Threads**: Injecting `500ms` lag or cutting Redis completely trips a Resilience4j circuit breaker + PostgreSQL `idempotency_key` fallback (`0` timeouts, `0` duplicate orders).
- **Kafka Blackout → Zero Dropped Events**: Stopping the broker mid-traffic buffers writes durably via a `SKIP_LOCKED` Transactional Outbox and delivers `100%` (`4,367 / 4,367`) on recovery.
- **Node Crash + Hot-SKU Storms → `200+ req/s` Sustained**: Killing a live node mid-surge leaves only a `0.07%` in-flight blip, while atomic SQL stock updates crush flash-sale `409` conflicts from **`2,076 → 0`**.
- 🔥 **Explore the full architecture, benchmarks & chaos playbooks:** [**chaos-lab/README.md**](./chaos-lab/README.md)

---

## 🧭 Design Decisions & Roadmap

### 💡 Conscious Trade-offs
- **Decoupled Agent Tools vs. Live Spring Boot Client**:
  To allow rapid prototyping and ensure the AI platform remained 100% testable in isolation, the LangGraph agent tools currently query rich domain fixtures (`mock_ecommerce.py`).
- **Next Milestone**:
  Wire the Python Agent tools directly to the live Java Spring Boot REST API (`http://localhost:8080/api/orders/{id}`) with graceful fallback to cached fixtures if the Java service is offline.

---

## 🚀 3-Step Quickstart

### Prerequisites
- Java 17+ & Node.js 18+
- Python 3.10+
- (Optional for full live persistence) Docker / PostgreSQL / Redis / Kafka

### Step 1: Start the Java Backend
```powershell
cd orders-service
# Optional: start Redis & Kafka via docker-compose
docker compose up -d
# Run Spring Boot service
cd ..
.\gradlew.bat :orders-service:bootRun
```
*API Swagger Docs: [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)*

### Step 2: Start the AI Service Platform
```powershell
cd AiProject
py -m pip install -r requirements.txt
# Copy template and add your Gemini / OpenAI API key
copy .env.template .env
py -m uvicorn ai_service_platform.main:app --port 8000 --reload
```
*API Swagger Docs: [http://127.0.0.1:8000/docs](http://127.0.0.1:8000/docs)*

### Step 3: Launch the Control Center UI
```powershell
cd control-center-ui
npm install
npm run dev
```
*Open in your browser: [http://localhost:5173/](http://localhost:5173/)*

### Container & Kubernetes (Optional)
```powershell
# 1. Build multi-stage image from repo root
docker build -f orders-service/Dockerfile -t orders-service:latest .

# 2. Deploy to Kubernetes (update ConfigMap/Secret in k8s/orders-service.yaml for your DB/Redis/Kafka)
kubectl apply -f k8s/orders-service.yaml
kubectl get pods -w

# 3. Port-forward Service and check readiness probe
kubectl port-forward svc/orders-service 18080:80
# http://localhost:18080/actuator/health/readiness
```

---

## 📁 Repository Layout

```text
├── orders-service/         # Spring Boot 3 Commerce Service + Dockerfile (Port 8080)
├── notification-service/   # Kafka Consumer Microservice (Port 8081)
├── common/                 # Shared Java DTOs (OrderCreatedEvent)
├── k8s/                    # Kubernetes manifests (Deployment, Service, HPA, PDB, ConfigMap, Secret)
├── chaos-lab/              # Multi-node Nginx, Toxiproxy, Prometheus, Grafana & k6 load tests
├── control-center-ui/      # React + Vite + Tailwind Mission Control (Port 5173)
├── AiProject/              # Standalone AI Platform (github.com/hk2257853/genai-service-platform)
└── orders-service/docker-compose.yml  # Local dev infra (Redis, Kafka, Kafka-UI)
```

---

## 📄 License
MIT

