# DigiBank — Production-Grade Online Banking & Real-Time ML Fraud Platform

A dual-portal digital banking platform built around an **immutable double-entry accounting ledger**, **deadlock-free deterministic row locking**, **PostgreSQL ACID idempotency**, **in-JVM ONNX Runtime fraud scoring (<20 ms)**, **real-time Redis velocity & SSE fan-out**, and **automated cash-flow intelligence**—engineered to run 100% free both locally and in the cloud ($0/month, no credit card required).

---

## Architecture Overview

```mermaid
flowchart LR
    React["React 19.3 + Vite + ECharts<br/>(Customer Portal &amp; Compliance Workbench)"] -->|REST + Idempotency-Key + JWT| API["Spring Boot 4.2 Modular Monolith<br/>(Java 21 Virtual Threads, 512MB RAM)"]
    API -->|EventStream SSE| React
    API -->|Pre-Lock Velocity Lua| Redis["Redis 8 / Aiven Valkey<br/>(Velocity Windows, Rate Limits, Pub/Sub)"]
    API -->|In-JVM Scoring < 1ms warm| ONNX["ONNX Runtime Java 1.32<br/>(LightGBM fraud_model.onnx)"]
    API -->|Sorted-UUID FOR UPDATE + ACID| PG["PostgreSQL 18 / Neon<br/>(Double-Entry Ledger, Outbox, Flyway)"]
    Outbox["Transactional Outbox Relay<br/>(SKIP LOCKED)"] -->|Updates Velocity &amp; Fans Out| Redis
    Python["Offline ML Pipeline (Python)<br/>LightGBM + SHAP + ONNX Export"] -.->|Bundled .onnx + manifest| ONNX
```

### Core Modules
| Module / Path | Technology | Responsibility |
| --- | --- | --- |
| `backend/src/main/java/com/digibank/identity` | Spring Security, JJWT 0.13.0 | Stateless JWTs, rotating `HttpOnly` refresh token families with reuse detection, cryptographically bound step-up OTPs, RBAC (`CUSTOMER`, `COMPLIANCE_OFFICER`, `ADMIN`) |
| `backend/src/main/java/com/digibank/ledger` | PostgreSQL 18, Flyway, JPA | Immutable `journal_entries` & monthly-partitioned `ledger_lines` (DB mutation triggers), 64-bit integer `*_minor` cents + ISO-4217, sorted-UUID locking, ACID `idempotency_keys` |
| `backend/src/main/java/com/digibank/accounts` | Spring WebMVC, JPA `@Version` | Checking/Savings accounts, internal clearing accounts, optimistic-locked virtual debit cards, keyset-paginated ledgers |
| `backend/src/main/java/com/digibank/risk` | ONNX Runtime 1.32.0, Redis Lua | Atomic 10m/1h/24h velocity Lua scripts, pre-lock 16-feature vector assembly, sub-20ms ONNX inference, SHAP-weighted reason codes, PSI drift monitoring, deterministic rule fallback |
| `backend/src/main/java/com/digibank/transfers` | Spring Scheduling, Outbox | `POSTED` / `AWAITING_MFA` / `HELD_FOR_REVIEW` state machine, 5-min MFA hold expiry sweeper, `SKIP LOCKED` recurring scheduled transfers |
| `backend/src/main/java/com/digibank/events` | Redis Pub/Sub, `SseEmitter` | `SKIP LOCKED` outbox relay updating Redis velocity idempotently and pushing live SSE updates |
| `backend/src/main/java/com/digibank/compliance` | PostgreSQL, Apache ECharts | Optimistic-locked fraud review queue, compensating post-settlement reversals, ledger inspector, 3-tier zero-sum reconciliation |
| `backend/src/main/java/com/digibank/analytics` | Statistics + Redis Cache + jsPDF | Recurring bill clustering, 90-day MAD Modified Z-score spend anomalies, 30-day p10/p50/p90 forecasts, client-side PDF monthly statements |
| `ml/` | Python, LightGBM, SHAP, onnxmltools | Synthetic dataset generator, model training, ONNX export (`zipmap=False`), parity & PR-AUC verification |

---

## One-Command Local Startup (Docker Compose)

1. Start the full stack (PostgreSQL 18, Redis 8, Spring Boot API capped at 512 MB RAM, and Nginx-served React SPA):
   ```bash
   docker compose up --build -d
   ```
2. Open the app at **`http://localhost:5173`** (API at `http://localhost:8080`, Prometheus metrics at `http://localhost:8080/actuator/prometheus`).
3. On startup, `DemoDataSeeder` idempotently seeds a 90-day banking history, recurring rent/utility bills, 2 statistical spend anomalies, a virtual debit card, and 4 pre-flagged compliance cases:
   - **Customer Demo**: `alice@digibank.demo` / `Customer!123` (or click **Customer (Alice)** on the login screen)
   - **Compliance Officer Demo**: `officer@digibank.demo` / `Officer!123` (or click **Compliance Officer** on the login screen)
   - Use the **Recruiter Demo & Traffic Simulator** drawer (bottom-right) to switch roles in 1 click, trigger `LOW` / `MEDIUM` (MFA) / `HIGH` (Compliance Hold) flows, or fire a **20-request concurrent burst**.

---

## Offline ML Evaluation & In-JVM ONNX Benchmarks

Generated from [`ml/train_fraud_model.py`](ml/train_fraud_model.py) and persisted in [`ml/artifacts/model-manifest.json`](ml/artifacts/model-manifest.json):

| Metric | Value |
| --- | --- |
| Training / Test Split | 24,000 train / 8,000 test (4.5% fraud rate) |
| **PR-AUC** | **0.9879** |
| **ROC-AUC** | **0.9993** |
| **Brier Score** | **0.0038** |
| **Recall @ 1% FPR** | **97.78%** |
| **ONNX vs LightGBM Max Diff** | **1.52e-7** |
| **ONNX Artifact Size** | **352 KB** (`fraud_model.onnx`) |
| **JVM Inference Latency** | **~0.25–1.0 ms warm** (startup warm-up pass ~8–13 ms; verified p99 < 20 ms) |

To retrain and verify the ML pipeline locally:
```bash
python3 -m venv ml/.venv
ml/.venv/bin/pip install -r ml/requirements.txt
ml/.venv/bin/python ml/train_fraud_model.py
ml/.venv/bin/pytest ml/tests -v
```

---

## Verification & Load Benchmarking

### Automated Backend Integration Suite (Real PostgreSQL 18 + Redis 8 via Testcontainers)
```bash
mvn -f backend/pom.xml test
```
Verifies:
- **Double-Spend Race Test**: 50 concurrent threads withdrawing the entire `$500` balance $\rightarrow$ exactly 1 succeeds, 49 fail cleanly, final balance `$0.00`.
- **Cross-Account Deadlock Test**: 50 simultaneous $A \to B$ + 50 simultaneous $B \to A$ transfers $\rightarrow$ 0 deadlocks and exact conservation of funds.
- **Idempotency Replay / 409 / 422 Test**: Exact JSON replay, `422` on payload mutation, `409` on concurrent `IN_PROGRESS`.
- **Ledger Immutability & 3-Tier Reconciliation**: DB triggers blocking `UPDATE`/`DELETE` on `ledger_lines`, `journal_entries`, and `audit_logs`, plus zero-sum checks across journals, currencies, and materialized balances.
- **ONNX Scoring, Redis Lua Velocity, Step-Up MFA & Compliance**: Sub-20ms p99 ONNX scoring, deterministic rule fallback on model failure, 3-attempt MFA lockout, 5-min hold expiry, optimistic-locked analyst verdicts, and compensating reversals.

### k6 Load & Contention Benchmark
With Docker Compose running (`http://localhost:8080`, 512 MB RAM container limit, HikariCP pool size 5):
```bash
docker run --rm -i --network host grafana/k6 run - < infra/k6/transfer_load_test.js
```
Drives 20 transfers/sec on a single hot sender-recipient account pair (`Alice -> Bob`) to verify deadlock-free row-lock serialization and zero balance drift.

**Observed Benchmark Results (301 concurrent transfers in 15.3s inside 512 MB Docker container):**
- **HTTP Requests**: `305` total (`19.92 req/s`), `0.00%` failures, `304/304` checks passed (`reconciliation HEALTHY`)
- **End-to-End HTTP Latency (hot-row serialized)**: `avg 69.96 ms`, `med 34.95 ms`, `p90 153.36 ms`, `p95 308.96 ms`, `max 781.39 ms`
- **In-JVM ONNX Inference (`/actuator/prometheus` `digibank_onnx_inference_duration_seconds`, `n=891`)**: `avg 0.63 ms`, `max 7.56 ms`, `0` fallbacks
- **DB Lock + Settlement Transaction (`digibank_transfers_db_lock_settlement_duration_seconds`, `n=891`)**: `avg 122.66 ms`, `max 792.42 ms`
- **Container Memory (after 3 burst runs)**: `456.5 MiB / 512 MiB` | **Reconciliation Discrepancies**: `0` (`digibank_reconciliation_discrepancies`)

---

## $0/Month Cloud Deployment Guide (No Credit Card Required)

DigiBank is pre-configured to fit inside free-tier limits (**512 MB RAM** backend, bounded **HikariCP pool of 5 connections**, **client-side PDF generation**, and **cross-origin `SameSite=None; Secure` refresh cookies**).

### 1. PostgreSQL — **Neon** ($0 Free Tier, No Credit Card)
1. Create a free Neon project and database `digibank`.
2. Copy the pooled JDBC host/credentials:
   - `POSTGRES_URL=jdbc:postgresql://<neon-host>/digibank?sslmode=require`
   - `POSTGRES_USER=<neon-user>`
   - `POSTGRES_PASSWORD=<neon-password>`

### 2. Redis / Valkey — **Aiven for Valkey** (Recommended) or **Redis Cloud** ($0 Free Tier, No Credit Card)
Any Redis-protocol TLS URL works via `REDIS_URL` (no code changes needed):
- **Aiven for Valkey (Free Plan — Recommended)**: 1 GB RAM, built-in TLS, no credit card, and no monthly command cap (supports all Lua velocity/rate-limit scripts and Pub/Sub). Create a Free Valkey service on Aiven and copy the Service URI (`rediss://default:<password>@<host>:<port>`) as `REDIS_URL`.
- **Redis Cloud (Free Essentials)**: 30 MB RAM, up to 30 connections, no credit card. Copy the connection endpoint with username/password as `redis://default:<password>@<host>:<port>` into `REDIS_URL`.
- **Upstash**: Also works (`rediss://default:<password>@<endpoint>:6379`) if your account still has its 1 free DB slot available.

### 3. Backend API — **Render** ($0 Free Docker Web Service, 512 MB RAM, No Credit Card)
1. Connect your GitHub repo on Render and deploy using [`infra/render.yaml`](infra/render.yaml) (or create a Docker Web Service pointing to `backend/Dockerfile` with Docker Context `backend`).
2. Set the environment variables:
   - `POSTGRES_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `REDIS_URL`
   - `JWT_SECRET` (random 64-char secret)
   - `CORS_ALLOWED_ORIGINS=https://<your-vercel-app>.vercel.app`
   - `COOKIE_CROSS_ORIGIN=true`
   - `COOKIE_SECURE=true`
   - `DB_POOL_SIZE=5`

### 4. Frontend SPA — **Vercel** ($0 Hobby Tier, No Credit Card)
1. Import the repository on Vercel with **Root Directory** set to `frontend` (`frontend/vercel.json` handles SPA rewrites).
2. Set environment variable:
   - `VITE_API_BASE_URL=https://<your-render-service>.onrender.com`
3. Deploy and visit your `https://<your-vercel-app>.vercel.app` URL — one-click **Customer (Alice)** and **Compliance Officer** demo buttons work immediately against the seeded 90-day Neon database!

---

## Live Demo Section

- **Local Live Demo**: Run `docker compose up --build -d` and open `http://localhost:5173`.
- **Production Free-Tier URLs**: Replace with your deployed Vercel & Render endpoints after completing steps 1–4 above (`https://<your-app>.vercel.app` + `https://<your-api>.onrender.com/actuator/health`).
