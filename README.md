# claim-service

[![CI](https://github.com/hanlinyah/claim-service/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/hanlinyah/claim-service/actions/workflows/ci.yml)

保險理賠案件服務。以理賠案件為主線的 Spring Boot 後端練習專案。

以「理賠案件」為主線，逐步實作 CRUD、分頁與索引、狀態機、併發派案、稽核、Redis 快取、
冪等給付、Docker、CI 與可觀測性。每個階段都附測試與筆記，方便回顧設計決策。

- 目前進度：Week 3 完成（給付冪等與併發、multi-stage Dockerfile、Compose 全棧、GitHub Actions CI、Prometheus 與 traceId、架構圖／ERD）
- 版本：`v0.3.0`（Week 3 基線；63 支測試）

## 技術棧

| 分類 | 使用 |
|---|---|
| 語言 / JDK | Java 21（Temurin 21.0.13.1） |
| 框架 | Spring Boot 4.2.0、Spring MVC、Spring Data JPA（Hibernate） |
| 資料庫 | MySQL 8.4（Docker） |
| 快取 | Redis 7.4（Docker；cache-aside，D11 啟用） |
| Schema 管理 | Flyway（`ddl-auto=validate`） |
| 測試 | JUnit 5、AssertJ、Mockito、Testcontainers 2.0.5 |
| 建置 | Maven 3.10.3（Wrapper 3.10.2） |
| CI | GitHub Actions（JDK 21 Temurin、Maven cache、Testcontainers） |
| 觀測 | Actuator、Micrometer、Prometheus（`/actuator/metrics`、`/actuator/prometheus`）、MDC traceId |
| 環境 | Windows 11 + Git Bash + Eclipse 4.42.0（Spring Tools 5.5.0） |

## 架構

```mermaid
flowchart LR
    Client([Client]) -->|"HTTP / JSON"| Filter["TraceIdFilter<br/>X-Trace-Id · MDC"]
    Filter --> Controller["ClaimController<br/>HTTP 語意"]
    Controller -->|"GET /claims/{id}"| Cache["ClaimCacheService<br/>cache-aside"]
    Cache -->|"命中"| Redis[("Redis 7.4")]
    Cache -->|"未命中／Redis 例外降級"| Service["ClaimService<br/>@Transactional 交易邊界"]
    Controller -->|"POST /claims/{id}/payout"| Payout["PayoutService<br/>Idempotency-Key · TransactionTemplate"]
    Controller -->|"其他 API"| Service
    Service --> Audit["ClaimAuditRepository"]
    Service --> Repo["ClaimRepository"]
    Payout --> PayoutRepo["ClaimPayoutRepository"]
    Payout -->|"changeStatus(PAID)"| Service
    Repo --> MySQL[("MySQL 8.4<br/>Flyway")]
    Audit --> MySQL
    PayoutRepo --> MySQL
    Service -. "發布事件" .-> Event["ClaimChangedEvent"]
    Event -. "AFTER_COMMIT 失效" .-> Evict["ClaimCacheEvictionListener"]
    Evict -. "刪 key" .-> Redis
    Actuator["Actuator · Micrometer"] -. "指標" .-> Service
    Prometheus["Prometheus scrape"] -->|"/actuator/prometheus"| Actuator
```

設計原則：

- **交易邊界在 Service**：一個業務用例一個交易；Controller 不開交易。
- **對外只回 DTO**：`open-in-view=false`，entity 離開 Service 即 detached，
  lazy 關聯不會在序列化時爆掉，API 契約也不被 DB schema 綁死。
- **錯誤回應一致**：所有錯誤都由 `GlobalExceptionHandler` 轉成同一個 envelope。
- **橫切關注點用 Filter**：traceId 在 `TraceIdFilter` 統一產生／驗證並寫入 MDC，業務程式碼不用理會。

### 給付冪等流程

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant P as PayoutService
    participant S as ClaimService
    participant DB as MySQL
    C->>P: POST /claims/{id}/payout<br/>Idempotency-Key
    P->>P: 驗證 key 格式；交易外查案件與既有給付
    alt 尚未給付（APPROVED）
        P->>DB: TransactionTemplate 開啟交易
        P->>DB: INSERT claim_payout（flush，unique 仲裁贏家）
        P->>S: changeStatus(PAID)
        S->>DB: UPDATE claim（version+1）、INSERT claim_audit
        DB-->>P: commit
        P-->>C: 200 PayoutResponse
    else 同 key 重放
        P-->>C: 200 回放第一次 payoutId／amount／paidAt
    else 不同 key
        P-->>C: 409 CLAIM_ALREADY_PAID
    end
```

### ERD

```mermaid
erDiagram
    CLAIM ||--o{ CLAIM_AUDIT : "claim_id（邏輯關聯，無 FK）"
    CLAIM ||--o| CLAIM_PAYOUT : "claim_id（UNIQUE）"

    CLAIM {
        BIGINT id PK
        VARCHAR claim_no UK "uk_claim_claim_no"
        VARCHAR policy_no
        VARCHAR claimant_name
        DECIMAL claim_amount "DECIMAL(15,2)"
        VARCHAR status "SUBMITTED/UNDER_REVIEW/APPROVED/REJECTED/PAID"
        VARCHAR assignee "nullable"
        BIGINT version "樂觀鎖"
        DATETIME created_at "idx(status, created_at)、idx(created_at)"
        DATETIME updated_at
    }
    CLAIM_AUDIT {
        BIGINT id PK
        BIGINT claim_id "idx(claim_id, id)，無 FK"
        VARCHAR action "STATUS_CHANGED/ASSIGNED/PAID"
        VARCHAR from_status "nullable"
        VARCHAR to_status "nullable"
        VARCHAR assignee "nullable"
        VARCHAR actor
        DATETIME created_at
    }
    CLAIM_PAYOUT {
        BIGINT id PK
        BIGINT claim_id UK "uk_claim_payout_claim"
        VARCHAR idempotency_key "uk_claim_payout_idem(claim_id, key)"
        DECIMAL amount "DECIMAL(15,2)"
        VARCHAR status "COMPLETED"
        DATETIME paid_at
    }
```

## API

| Method | Path | 說明 | 成功狀態 |
|---|---|---|---|
| POST | `/api/v1/claims` | 建立理賠案件 | `201` + `Location` |
| GET | `/api/v1/claims/{id}` | 查詢單筆（cache-aside） | `200` |
| GET | `/api/v1/claims?status=&page=&size=` | 分頁查詢 | `200` |
| PATCH | `/api/v1/claims/{id}/status` | 變更狀態（狀態機） | `200` |
| POST | `/api/v1/claims/{id}/assign` | 派案（樂觀鎖） | `200` |
| POST | `/api/v1/claims/{id}/payout` | 給付（冪等，須帶 `Idempotency-Key`） | `200` |
| GET | `/actuator/health` | 健康檢查（DB、Redis） | `200` |
| GET | `/actuator/health/liveness` | 存活探針（只看 `livenessState`） | `200` |
| GET | `/actuator/health/readiness` | 就緒探針（`readinessState`＋DB） | `200` |
| GET | `/actuator/metrics` | 指標查詢（JSON，除錯用） | `200` |
| GET | `/actuator/prometheus` | Prometheus 格式指標（scrape 用） | `200` |

> `PATCH /status`、`POST /assign`、`POST /payout` 可帶 `X-Actor` header（預設 `system`）；動作會寫入 `claim_audit`，與業務更新同一個交易。

### 回應格式

```json
{
  "code": "OK",
  "message": "success",
  "data": { }
}
```

| code | HTTP | 情境 |
|---|---|---|
| `OK` | 200 / 201 | 成功 |
| `VALIDATION_FAILED` | 400 | Bean Validation 失敗（欄位錯誤） |
| `INVALID_REQUEST` | 400 | JSON 格式錯誤、參數型別錯誤（例：`status=FOO`）、缺少必要 header |
| `INVALID_IDEMPOTENCY_KEY` | 400 | `Idempotency-Key` 格式不符（須為 1–64 字元英數、`-`、`_`） |
| `CLAIM_NOT_FOUND` | 404 | 查無此 id |
| `DUPLICATE_CLAIM_NO` | 409 | 違反唯一鍵 |
| `INVALID_STATUS_TRANSITION` | 409 | 非法狀態轉移（例：`PAID` → `SUBMITTED`） |
| `CONCURRENT_UPDATE` | 409 | 樂觀鎖衝突，請重讀最新資料後重試 |
| `CLAIM_ALREADY_ASSIGNED` | 409 | 案件已派案，不可重複指派 |
| `CLAIM_NOT_ASSIGNABLE` | 409 | 目前狀態不可派案（僅 `SUBMITTED` 可派） |
| `CLAIM_ALREADY_PAID` | 409 | 案件已用不同 `Idempotency-Key` 給付過 |
| `INTERNAL_ERROR` | 500 | 未預期錯誤（不洩漏 stack trace） |

### 分頁規則

- `page` 從 **0** 開始（Spring Data 慣例），預設 `0`
- `size` 預設 `20`，上限 `100`（超出會夾住，不回 400）
- 排序固定 `createdAt DESC, id DESC`（以 `id` 當 tie-breaker，避免同時間資料在翻頁時重複或遺漏）
- `status` 可選，值為 `SUBMITTED`、`UNDER_REVIEW`、`APPROVED`、`REJECTED`、`PAID`

### 範例

```bash
# 建立（中文姓名請用 UTF-8 檔案，見「本機踩坑備忘」）
curl.exe -i -X POST http://localhost:8080/api/v1/claims \
  -H "Content-Type: application/json" \
  --data-binary @http/create-claim.json

# 查詢單筆
curl.exe http://localhost:8080/api/v1/claims/1

# 分頁 + 狀態篩選
curl.exe "http://localhost:8080/api/v1/claims?status=SUBMITTED&page=0&size=5"

# 變更狀態（狀態機；非法轉移回 409 INVALID_STATUS_TRANSITION）
curl.exe -i -X PATCH http://localhost:8080/api/v1/claims/1/status \
  -H "Content-Type: application/json" \
  -H "X-Actor: adjuster-007" \
  -d '{"status":"UNDER_REVIEW"}'

# 派案（樂觀鎖；重複派案回 409 CLAIM_ALREADY_ASSIGNED）
curl.exe -i -X POST http://localhost:8080/api/v1/claims/1/assign \
  -H "Content-Type: application/json" \
  -H "X-Actor: supervisor-01" \
  -d '{"assignee":"adjuster-001"}'

# 給付（限 APPROVED；同 key 重送回同一筆結果，不同 key 回 409 CLAIM_ALREADY_PAID）
curl.exe -i -X POST http://localhost:8080/api/v1/claims/1/payout \
  -H "Idempotency-Key: payout-20261217-001" \
  -H "X-Actor: adjuster-001"

# 錯誤案例：參數型別錯誤 → 400 INVALID_REQUEST
curl.exe -i "http://localhost:8080/api/v1/claims?status=FOO"
```

`http/create-claim.json`：

```json
{"policyNo":"P2026001","claimantName":"王小明","claimAmount":12500.50}
```

## 快取（Week 2 D11–D12）

`GET /api/v1/claims/{id}` 走 cache-aside：

| 項目 | 設計 |
|---|---|
| key | `claim:v1:{id}`（`v1` 為 DTO 格式版本） |
| 值 | `ClaimResponse` 的 JSON（`StringRedisTemplate`） |
| TTL | 5 分鐘 + 0–60 秒隨機 jitter（避免同時過期） |
| 穿透 | 查無資料寫入 `__NULL__`，TTL 30 秒 |
| 降級 | Redis 例外 → 記 `redis_error` → 直接查 DB |
| 指標 | `claim.cache.requests{result=hit\|miss\|null_hit\|redis_error}` |
| 失效 | 寫入 commit 後刪除 `claim:v1:{id}`（`ClaimChangedEvent` + `@TransactionalEventListener(AFTER_COMMIT)`）；刪除失敗靠 TTL 保底 |

- 快取封裝在 `ClaimCacheService`；`ClaimService` 不知道快取存在，只發布 `ClaimChangedEvent`。
- `ClaimCacheEvictionListener` 在交易 commit 後刪 key；rollback 或 409 不會刪。
- 快取損壞（無法反序列化）會自動刪除並回源。
- JSON 使用 Boot 4 內建的 Jackson 3（`tools.jackson.*`）。

```bash
# 看 hit／miss 計數
curl.exe -s http://localhost:8080/actuator/metrics/claim.cache.requests

# 看 key 與 TTL
docker exec claim-redis redis-cli TTL claim:v1:1
```

## 給付冪等（Week 3 D15）

`POST /api/v1/claims/{id}/payout`：無 request body，給付金額＝案件 `claimAmount`；必須帶 header `Idempotency-Key`（符合 `^[A-Za-z0-9_-]{1,64}$`）。

| 情境 | 結果 |
|---|---|
| 首次給付（案件 `APPROVED`） | `200`；`claimStatus=PAID`、`payoutStatus=COMPLETED`、`claimVersion` 進 1；寫入 `claim_payout` 與 `PAID` 稽核 |
| 同 key 重送 | `200`，回放第一次的 `payoutId`／`amount`／`paidAt`；不重複寫入、不重寫稽核 |
| 不同 key 重送 | `409 CLAIM_ALREADY_PAID` |
| 缺 header | `400 INVALID_REQUEST` |
| key 格式不符 | `400 INVALID_IDEMPOTENCY_KEY` |
| 案件非 `APPROVED` | `409 INVALID_STATUS_TRANSITION` |
| 查無案件 | `404 CLAIM_NOT_FOUND` |

設計重點：

- 資料表 `claim_payout`：`UNIQUE uk_claim_payout_claim (claim_id)` 確保一案最多一筆給付；`UNIQUE uk_claim_payout_idem (claim_id, idempotency_key)` 防止同案同 key 重複寫入。
- `PayoutService.payout()` **刻意不加 `@Transactional`**：用 `TransactionTemplate` 開交易寫入；撞 unique／樂觀鎖／非法轉移時在交易外 catch，再用新查詢重查贏家 → 同 key 重放、不同 key `409 CLAIM_ALREADY_PAID`。
- 交易內**先 insert payout 並 flush**，再呼叫 `ClaimService.changeStatus(PAID)`（同一交易更新案件、寫稽核、發 `ClaimChangedEvent`）；任何一步失敗全部 rollback。
- 時間欄位寫入前 `truncatedTo(ChronoUnit.MICROS)`，避免 Windows 100ns 精度與 MySQL `DATETIME(6)` 不一致。

```json
{
  "payoutId": 1,
  "claimId": 1,
  "idempotencyKey": "payout-20261217-001",
  "amount": 12500.50,
  "payoutStatus": "COMPLETED",
  "paidAt": "2026-12-17T20:40:24.647575",
  "claimStatus": "PAID",
  "claimVersion": 3
}
```

## Docker 與 Compose（Week 3 D16–D17）

multi-stage build：builder 用 `maven:3.9-eclipse-temurin-21` 編譯，runtime 用 `eclipse-temurin:21-jre-jammy` 只帶 JRE；`.dockerignore` 排除 `target/`、`.git/`、IDE 與文件。

| 項目 | 設計 |
|---|---|
| builder | `COPY pom.xml` → `dependency:go-offline` → `COPY src` → `package -DskipTests` |
| runtime | JRE 21（jammy）＋`curl`（healthcheck 用）；`USER app`（uid/gid 1001、nologin） |
| 啟動 | exec form `ENTRYPOINT ["java", "-jar", "/app/app.jar"]`（Java 是 PID 1，收得到 SIGTERM） |
| app service | `depends_on` MySQL／Redis `service_healthy`；`mem_limit: 512m`；`JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75` |
| probes | liveness 只看 `livenessState`；readiness 含 `readinessState`＋`db`（Redis 不列入） |
| shutdown | `server.shutdown=graceful`（25s）＋Compose `stop_grace_period: 30s` |
| 實測 | image 約 356 MB；heap 上限 384 MiB；啟動 8.3s；記憶體 309.4 MiB / 512 MiB |

```bash
# 全棧啟動（app + MySQL + Redis）
docker compose up -d --build
docker compose ps

curl.exe http://localhost:8080/actuator/health
curl.exe http://localhost:8080/actuator/health/liveness
curl.exe http://localhost:8080/actuator/health/readiness

# 驗 graceful shutdown（會看到 Commencing / Graceful shutdown complete）
docker compose stop app
docker compose logs --tail 20 app
docker compose start app
```

- app 內用 service name `mysql:3306`、`redis:6379`；容器內的 `localhost` 是容器自己。
- `mem_limit: 512m` ＋ `MaxRAMPercentage=75` → 最大 heap 約 384 MiB，其餘留給 metaspace、執行緒與 native。
- readiness 用於 healthcheck：DB 不可用時回 503；Redis 掛掉只降級查 DB，不算 not ready。
- Compose 的 healthcheck 只標記狀態，不會自動重啟 unhealthy 容器；正式環境由 orchestrator 的 probes 處理。
- D16 單容器階段曾用 `host.docker.internal` 連宿主機；D17 已改為 Compose service name。

## CI（Week 3 D18）

GitHub Actions：`.github/workflows/ci.yml`，在 `ubuntu-latest` 上以 JDK 21 跑 `./mvnw -B verify`（單元＋整合測試 63 支）。

| 項目 | 設計 |
|---|---|
| 觸發 | `push` 僅 `master`；`pull_request` 僅對 `master`（feature branch 靠 PR 跑 CI，不重複觸發） |
| 權限 | `permissions: contents: read`（最小權限；PR 事件不暴露 secrets） |
| 併發 | `concurrency: ci-${{ github.ref }}`＋`cancel-in-progress: true`（同 ref 新 push 取消舊 run） |
| 步驟 | `checkout@v4` → `setup-java@v4`（temurin 21、`cache: maven`）→ `chmod +x mvnw` → `./mvnw -B verify` → 上傳 Surefire 報告 |
| Testcontainers | runner 內建 Docker，測試自己起 `mysql:8.4`／`redis:7.4`，不需 `docker compose up` |
| 報告 | `actions/upload-artifact@v4`，`if: always()`（測試失敗也保留報告） |
| PR 流程 | feature branch → PR（CI 綠）→ merge；`master` 的 push run 再做最後確認 |

- workflow 檔在 PR head branch 上也會被執行：`pull_request` 事件是從 PR 分支讀 workflow 定義，所以「新增 CI 的 PR」能自我驗證。
- `actions/checkout` 在 PR 事件 checkout 的是 `refs/pull/<N>/merge`（head 合併進 base），測的是整合結果。
- 只 push feature branch、尚未開 PR 時不會有 run，這是 `push.branches: [master]` 的預期行為。

## 可觀測性（Week 3 D19）

### 指標（Micrometer + Prometheus）

加入 `micrometer-registry-prometheus`，`/actuator/prometheus` 以 Prometheus 文字格式輸出；所有指標帶 `application="claim-service"` label。

| 指標 | 用途 |
|---|---|
| `http_server_requests_seconds_count`／`_bucket` | HTTP 流量、狀態分類、延遲 P95／P99（已開 `percentiles-histogram`） |
| `jvm_memory_used_bytes`／`jvm_gc_pause_seconds` | heap／nonheap 使用量、GC 暫停 |
| `hikaricp_connections_*` | DB 連線池使用與等待 |
| `claim_cache_requests_total{result=hit\|miss\|null_hit\|redis_error}` | 自訂快取命中率（Micrometer `claim.cache.requests` 轉換而來；第一次有樣本才出現） |

- `/actuator/metrics` 是 JSON 查詢用；`/actuator/prometheus` 是給 Prometheus 定期 scrape 的格式。
- 自訂 metric 在 `ClaimCacheService` 以 Micrometer `Counter` 記錄（D11 加入）。

### Trace ID（MDC）

`TraceIdFilter`（`common/TraceIdFilter.java`，`OncePerRequestFilter`＋`Ordered.HIGHEST_PRECEDENCE`）：

- 讀取 `X-Trace-Id`（須符合 `^[A-Za-z0-9_-]{8,64}$`），沒有或格式不符就產生 32 碼 hex UUID。
- 寫入 MDC `traceId`，並在回應 header 回傳 `X-Trace-Id`。
- `logging.pattern.level: "%5p [traceId=%X{traceId:-}]"`，每行 log 都帶 traceId；`finally` 移除 MDC，避免執行緒池污染。
- 容器 log 預設 UTC（`Z`）；要本地時間可設 `TZ=Asia/Taipei`。

```bash
curl.exe -i "http://localhost:8080/api/v1/claims?status=FOO" -H "X-Trace-Id: drill-trace-0001"
docker compose logs --tail 30 app | grep drill-trace-0001
# 2026-12-22T21:52:43.478Z  WARN [traceId=drill-trace-0001] 1 --- [claim-service] ... invalid request parameter: status=FOO
```

### JVM 排查

- runtime image `eclipse-temurin:21-jre-jammy` 是 **JRE**，沒有 `jcmd`／`jstack`／`jfr`（只有 `java`）。
- 排查演練用本機 JDK 21 跑 `java -jar target/claim-service-0.3.0.jar`，再以 `jcmd <pid>` 操作：
  - `jcmd -l`、`jcmd <pid> VM.version`、`jcmd <pid> VM.flags`
  - `jcmd <pid> GC.heap_info`（G1 total／used、Metaspace）
  - `jcmd <pid> Thread.print`（＝`jstack <pid>`；沒有 `Thread_info` 這個命令）
  - `jcmd <pid> JFR.start name=drill duration=30s filename=drill.jfr settings=profile` → 30 秒後自動寫檔
- 容器排查替代方案：JDK debug image／ephemeral debug container、Actuator `threaddump`（需權限保護）、啟動參數 `-XX:StartFlightRecording=...`。
- `*.jfr`、`*.hprof`、`threaddump*.txt` 已列入 `.gitignore`，不進版控。

## 本機啟動

前置：JDK 21、Docker Desktop（Linux containers）。

```bash
# 只起 MySQL／Redis，app 用本機 Maven 跑
docker compose up -d mysql redis
./mvnw spring-boot:run        # Git Bash
# PowerShell: .\mvnw.cmd spring-boot:run

curl.exe http://localhost:8080/actuator/health
```

> 若要跑容器版全棧，改用 `docker compose up -d --build`，此時不要再啟動本機 app（8080 會衝突）。

環境變數（都有預設值，不設也能跑）：

| 變數 | 預設 |
|---|---|
| `DB_URL` | `jdbc:mysql://localhost:3306/claim?...` |
| `DB_USERNAME` | `claim` |
| `DB_PASSWORD` | `claim` |
| `REDIS_HOST` | `localhost` |
| `REDIS_PORT` | `6379` |

## 測試

```bash
./mvnw -B verify              # 全部（63 支）
./mvnw -B -Dtest=ClaimServiceTest test
./mvnw -B -Dtest=ClaimApiIntegrationTest#search_filtersByStatus test
```

> PowerShell 請把 `./mvnw` 換成 `.\mvnw.cmd`。

- **不需要先 `docker compose up`**：Testcontainers 會自己起 `mysql:8.4` 與 `redis:7.4` 容器，Flyway 在容器內重建 schema。
- 只需要 **Docker 在執行**。
- 測試分層：
  - `ClaimServiceTest`：純單元測試（Mockito，不啟動 Spring，毫秒級）
  - `ClaimStatusTest`：狀態機轉換表（純單元）
  - `ClaimAssignmentTest`：派案 domain 規則（純單元）
  - `TraceIdFilterTest`：traceId 傳入合法值／缺省產生／非法替換／例外仍清 MDC（純單元）
  - `ClaimApiIntegrationTest`：`@SpringBootTest` + MockMvc + 真 MySQL + Redis（HTTP 語意、序列化、交易）
  - `ClaimRepositoryTest`：真 MySQL 的約束驗證（unique key、DECIMAL scale）
  - `ClaimOptimisticLockTest`：detached 快照的版本衝突（真 MySQL，刻意不加外層交易）
  - `ClaimAssignConcurrencyTest`：10 threads 併發派案（barrier 卡在讀取後、寫入前）
  - `ClaimAuditIntegrationTest`：稽核寫入、失敗轉移不留紀錄（MockMvc + 真 MySQL）
  - `ClaimAuditRollbackTest`：交易 rollback（`TransactionTemplate`，刻意不加測試交易）
  - `ClaimCacheIntegrationTest`：cache hit／null sentinel／TTL／壞資料（真 MySQL + Redis）
  - `ClaimCacheInvalidationTest`：寫入後失效、409／rollback 不失效（真 MySQL + Redis）
  - `ClaimPayoutIntegrationTest`：給付成功／同 key 重放／不同 key 409／header 與 key 驗證（MockMvc + 真 MySQL + Redis，刻意不加 `@Transactional`）
  - `ClaimPayoutConcurrencyTest`：10 threads 併發給付（同 key 全部回同一筆；不同 key 只有 1 筆成功）
  - `ClaimServiceApplicationTests`：context 載入 + schema validate

## 資料庫

- Schema 由 Flyway 管理，`spring.jpa.hibernate.ddl-auto=validate`
- `V1__create_claim.sql`：建立 `claim` 表
- `V2__add_claim_indexes.sql`：`(status, created_at)`、`(created_at)` 索引
- `V3__add_claim_version.sql`：樂觀鎖 `version` 欄位
- `V4__add_claim_assignee.sql`：派案 `assignee` 欄位
- `V5__create_claim_audit.sql`：稽核表 `claim_audit`
- `V6__create_claim_payout.sql`：給付表 `claim_payout`（unique `claim_id`、unique `(claim_id, idempotency_key)`）
- **已套用的 migration 不可修改**；任何變更都要新增 `V{n}__*.sql`
- 索引設計與 `EXPLAIN` 前後對照：見 [`docs/notes.md`](docs/notes.md) 第六節

### 查詢效能實測（Week 2 D13）

| 情境 | 寫法 | 讀取列數 | 時間 |
|---|---|---|---|
| 深分頁 | `ORDER BY ... LIMIT 20 OFFSET 9900` | 9,920 + 排序 | 7.3 ms |
| 同上 + `FORCE INDEX` | 走 `created_at` 索引但需回表 | 9,920 | 31.6 ms（更慢） |
| keyset 分頁 | `created_at < ? OR (= ? AND id < ?)` | 20 | 0.13 ms |
| 函式包住欄位 | `WHERE DATE(created_at) = ?` | 10,000 | 6.55 ms |
| 範圍條件 | `WHERE created_at >= ? AND created_at < ?` | 0 | 0.01 ms |

- 列表 API 目前仍是 offset 分頁；keyset 只在實驗中驗證（見已知限制）。
- 沒有為假想查詢建索引：`policy_no` 的索引量完（3.84ms → 0.07ms）即刪除。

本機重置資料庫：

```bash
docker compose down -v
docker compose up -d
```

## 實測數據總表（`v0.3.0`）

### 測試與併發

| 項目 | 結果 |
|---|---|
| `./mvnw -B verify` | 63 支全綠（15 個測試類別；單元＋Testcontainers 整合） |
| CI | GitHub Actions `ubuntu-latest`、Temurin 21；PR 與 `master` push run 皆 success（PR #1–#5） |
| 併發派案（樂觀鎖） | 10 threads → 1 成功、9 個 `ObjectOptimisticLockingFailureException`／`CONCURRENT_UPDATE` |
| 給付冪等：同 key 10 threads | 全部成功且同一 `payoutId`／`paidAt`；`claim_payout` 1 筆、稽核 3 筆、`version=3` |
| 給付冪等：不同 key 10 threads | 1 成功、9 個 `CLAIM_ALREADY_PAID`；`claim_payout` 仍 1 筆 |
| 稽核 rollback | 業務失敗（非法轉移／樂觀鎖）不留稽核紀錄 |

### 效能與容器

| 項目 | 結果 |
|---|---|
| 複合索引 `(status, created_at)`（5 萬筆） | 129 ms → 3.49 ms（讀取 50,000＋filesort → 20，約 37 倍） |
| 深分頁 offset（1 萬筆 offset 9900） | 7.3 ms；keyset `0.13 ms`（約 57 倍，實驗驗證、列表 API 仍 offset） |
| `policy_no` 索引實驗 | 3.84 ms → 0.07 ms（量完即刪） |
| Docker image | 約 356 MB；builder `maven:3.9-eclipse-temurin-21`、runtime `eclipse-temurin:21-jre-jammy`；non-root `uid=1001` |
| 只改 `src` 重新 `package` | 5.8 s（依賴層命中 cache） |
| Compose 容器記憶體 | `mem_limit 512m`＋`MaxRAMPercentage=75` → heap 384 MiB；實際 309.4 MiB／512 MiB（60.43%） |
| 啟動／關閉 | 啟動 8.259 s；graceful shutdown log `Commencing` → `complete`（JPA／Hikari 依序關閉） |

### 可觀測性與 JVM

| 項目 | 結果 |
|---|---|
| `/actuator/prometheus` | `jvm_memory_used_bytes`（Eden 4.8 MB、Tenured 35 MB、Metaspace 95 MB）、`http_server_requests_seconds_count`＋histogram bucket |
| traceId | `X-Trace-Id: drill-trace-0001` → 回應 header 同值、log `WARN [traceId=drill-trace-0001] ... invalid request parameter: status=FOO` |
| `jcmd VM.flags`（本機） | `-XX:+UseG1GC`、`MaxHeapSize=6362759168`（依宿主機；容器內為 384 MiB） |
| `jcmd GC.heap_info` | G1 total 221,184K／used 148,669K；Metaspace used 92,254K |
| `jcmd Thread.print` | 31 threads；`-l` 顯示 `Locked ownable synchronizers: - None` |
| JFR | `JFR.start duration=30s settings=profile` → `drill.jfr` 368,229 bytes（已加入 `.gitignore`） |

## 目錄結構

```
claim-service/
├── .github/
│   └── workflows/
│       └── ci.yml              # GitHub Actions（push master／PR master）
├── docs/
│   ├── notes.md                # 技術問答總筆記（原理、設計取捨、實測數據、踩坑速查）
│   └── demo.md                 # 專案導覽（3／5 分鐘）、Live Demo 指令、常見追問
├── http/
│   └── create-claim.json       # UTF-8 測試 payload
├── src/main/java/com/example/claim/
│   ├── claim/                  # Claim 領域（entity、service、controller、mapper、dto）
│   ├── cache/                  # cache-aside（ClaimCacheService）
│   ├── audit/                  # claim_audit（entity、repository、action）
│   ├── payout/                 # 給付（ClaimPayout、PayoutService、PayoutResponse）
│   └── common/                 # ApiResponse、PageResponse、ErrorCode、例外處理、TraceIdFilter
├── src/main/resources/
│   ├── application.yml
│   └── db/migration/           # Flyway
├── src/test/java/com/example/claim/
│   └── support/                # MySqlTestcontainers、RedisTestcontainers
├── Dockerfile                  # multi-stage（Maven builder + JRE runtime、non-root）
├── .dockerignore
├── docker-compose.yml
└── pom.xml
```

## 本機踩坑備忘（Windows / Git Bash）

| 症狀 | 原因 | 解法 |
|---|---|---|
| `curl -d '{"claimantName":"王小明"}'` → `Invalid UTF-8 start byte 0xa4` | `curl.exe` 是原生程式，命令列參數被轉成 ANSI（CP950/Big5） | 用 UTF-8 檔 + `--data-binary @file` |
| mysql CLI 中文顯示亂碼、中文條件查不到但**不報錯** | client 字集 fallback 成 `latin1`（container 無 `LANG`） | `--default-character-set=utf8mb4` |
| 想驗證編碼是否正確 | `HEX()` 只看 bytes，看不出字集標籤 | 用 `LENGTH()` + `CHAR_LENGTH()`：中文應為 `3 × 字數` |
| Eclipse `pom.xml` 紅叉 `cvc-elt.1.a` | XML Language Server schema 驗證 | 不影響 Maven；可關閉外部資源驗證 |

CLI 小抄：

```bash
alias claimdb='docker exec -i claim-mysql mysql -uclaim -pclaim --default-character-set=utf8mb4 claim'
claimdb -e "SELECT id, claim_no, claimant_name, status FROM claim LIMIT 5"
```

## 設計取捨（為什麼這樣做）

| 決策 | 理由 |
|---|---|
| Service 回 DTO，不回 entity | `open-in-view=false`、避免 lazy 序列化問題、API 契約與 schema 解耦 |
| 自訂 `PageResponse`，不回 `Page` | `PageImpl` 的 JSON 結構不穩定，且會暴露 `pageable`、`sort` 等內部欄位 |
| 金額在 `Claim` 建構子 `setScale(2, HALF_UP)` | DB 的 `DECIMAL(15,2)` 只是保底；避免「回應值」與「入庫值」不一致 |
| `size` 夾在 1–100 | 防止 `size=1000000` 打爆 DB 與記憶體 |
| 查詢用 `@Transactional(readOnly = true)` | 關閉 dirty checking、允許唯讀連線路由 |
| `ddl-auto=validate` + Flyway | schema 變更可追蹤、可重現；`validate` 只防呆（不驗 precision / unique / index） |
| 派案與狀態機脫鉤 | 派案只設 `assignee`；狀態由狀態機管理，避免兩條路徑都能改狀態 |
| flush 後才組 DTO | `@Version`、`@PreUpdate` 在 flush 才生效；先 flush 才能回傳 DB 的結果 |
| 併發測試用 barrier 卡在讀取後 | 只同步「起跑」會 flaky；要讓所有交易都讀到同一版本再寫 |
| 稽核與業務同交易 | 業務失敗不留稽核；避免 `REQUIRES_NEW` 造成紀錄與事實不符 |
| 稽核表不加 FK | 稽核需長期保留，不應被案件刪除限制；用 `claim_id` + index |
| 快取放 `ClaimCacheService` | domain service 不依賴 Redis；讀取加速與業務規則分離 |
| 快取 null 用 `__NULL__` + 30 秒 TTL | 防穿透，又不會讓新建資料長時間 404 |
| TTL 加 0–60 秒 jitter | 避免大量 key 同時過期（雪崩） |
| Redis 例外降級 DB | 快取是加速器，不該讓讀取全掛 |
| 快取失效用事件解耦 | `ClaimService` 不依賴快取層，避免循環依賴 |
| 只在 commit 後刪快取 | rollback 不白刪；避免交易內刪除後被併發讀補回舊值 |
| 刪快取而不是更新快取 | 避免雙寫順序問題；下次讀自然回源 |
| 狀態轉移集中在一張表 | 規則可窮舉測試；新增狀態只改一處；非法轉移回 409 |
| 不為假想查詢建索引 | 每個索引都是寫入與空間成本；先有查詢路徑再建（`policy_no` 測完即刪） |
| 慢 SQL 以 `EXPLAIN ANALYZE` 實測為準 | 估計值可能與實際差一個量級；有索引也不一定比較快（回表成本） |
| 給付用 `Idempotency-Key` + unique `claim_id` | 狀態機只擋「已 PAID」，分不出同請求重試與新請求；unique 由 DB 仲裁併發贏家 |
| `PayoutService` 不加 `@Transactional`，改用 `TransactionTemplate` | duplicate key 後交易已 rollback-only，必須在交易外 catch 才能用新查詢重放贏家結果 |
| 交易內先 insert payout 再改狀態 | 讓 unique constraint 最早決定贏家；狀態、稽核、payout 成敗一致 |
| 同 key 重放回第一次的 `paidAt` | 冪等要求結果一致；重算時間會讓 client 無法對帳 |
| 時間欄位 `truncatedTo(MICROS)` | Windows 100ns 與 MySQL `DATETIME(6)` 精度不同；避免第一次回應與重放不一致 |
| multi-stage build（Maven builder + JRE runtime） | 最終 image 不含 JDK／Maven／原始碼／依賴快取，約 356 MB、攻擊面更小 |
| 先 `COPY pom.xml` 再 `COPY src` | 依賴層可重用；只改程式時 `package` 5.8s，不用重抓依賴 |
| 容器以 non-root（uid 1001）執行 | 降低應用被利用後的影響；`docker exec claim-app id` 可驗證 |
| D16 單容器用 `host.docker.internal` 連 DB／Redis | 連宿主機 Compose 曝露的 port；D17 已改 service name 與 healthcheck |
| app 用 service name 連 MySQL／Redis | Compose default network 的 DNS；容器內 `localhost` 是容器自己 |
| readiness 含 DB、不含 Redis | DB 是接流量的必要條件；Redis 是加速器，掛掉可降級查 DB |
| liveness 不含外部依賴 | 避免 DB／Redis 短暫異常造成容器重啟風暴 |
| `mem_limit` + `MaxRAMPercentage=75` | 讓 JVM 依 cgroup 上限縮放 heap，留 25% 給非 heap 記憶體 |
| `stop_grace_period` 大於 shutdown timeout | 讓 Spring 完成進行中請求；Docker 預設 10 秒會提前 SIGKILL |
| exec form entrypoint | Java 是 PID 1，SIGTERM 才能觸發 graceful shutdown |
| CI `push` 限 `master`＋`pull_request` 限 `master` | feature branch 靠 PR 跑 CI，避免 push 與 PR 重複觸發 |
| `chmod +x mvnw`（workflow）＋git 設 executable | 舊 repo 的 `mvnw` mode 是 100644；雙保險避免 runner 權限錯誤 |
| `permissions: contents: read` | 最小權限；fork PR 的 token 也唯讀，降低風險 |
| `concurrency`＋`cancel-in-progress` | 連續 push 只留最新 run，省 runner 與等待時間 |
| Surefire 報告用 `if: always()` 上傳 | 測試失敗時仍能下載報告排查，不必重跑 |
| 自訂 `TraceIdFilter`（不引入 Micrometer Tracing） | 單體服務零額外依賴即可有 traceId；多服務再上 W3C `traceparent`／spanId |
| 外部 `X-Trace-Id` 要驗格式 | 方便追蹤又防 CRLF log injection、超長字串 |
| traceId 放 MDC 並在 `finally` remove | 執行緒池重用時不污染下一個 request |
| 開 `percentiles-histogram.http.server.requests` | 才能用 `histogram_quantile` 算 P95／P99；成本是 bucket series 增加 |
| metrics 加 `application` tag | 多服務彙整時可區分來源 |
| runtime 不放 JDK 工具 | JRE image 小、攻擊面小；排查改用本機 JDK／debug image／Actuator |

## 已知限制與後續

- 尚無角色與權限控管（誰能派案、誰能核准）
- `X-Actor` 尚未接驗證，可任意偽造；稽核尚無查詢 API 與保留政策
- client 尚未帶 `expectedVersion`；樂觀鎖只防同時寫入，不防「根據舊畫面做的決定」
- 換人／取消派案尚未實作（目前重複派案一律 409）
- `claimNo` 以 UUID 產生，不可排序、無業務語意
- 快取失效仍有讀寫競態窗口（延遲雙刪／版本號未做），最長由 TTL 5 分鐘收斂
- 快取刪除失敗只記 warn 並靠 TTL，尚無 outbox／binlog 補償
- 熱門 key 擊穿（single-flight／邏輯過期）尚未處理；列表查詢未快取
- 尚未加入 local cache（多層快取）與多實例失效情境
- 給付僅標記 `COMPLETED`，尚無真實金流／出款檔或沖正（退款）流程
- `claim_payout` 的 idempotency key 永久保留、無過期清理；未來 request 若有 body 需再比對 request hash
- 給付端目前沒有查詢 API（只能用 claim 狀態判斷是否已給付）
- 列表查詢使用 offset 分頁，深頁面成本 O(offset)；keyset／cursor 分頁僅實驗驗證、尚未上線
- 無 CD／自動部署與 staging 環境；CI 僅 build＋test，尚無 coverage 門檻與靜態分析
- 無 OpenAPI 文件（Week 4）
- Compose 的 healthcheck 只標記狀態，不會自動重啟 unhealthy 容器；正式環境需 orchestrator 的 readiness／liveness probe
- MySQL／Redis 的 3306／6379 仍曝露到宿主機（練習方便），正式環境應移除
- image 基底使用 rolling tag（未 pin digest），正式環境應鎖定版本
- `docker-compose.yml` 的密碼為練習用固定值，正式環境需外部化
- `/actuator/health` 目前 `show-details: always`，正式環境應關閉
- `/actuator/prometheus` 未認證且含 JVM／DB 指標；正式環境應限制在內網或加認證
- 尚未架 Prometheus server／Grafana／告警規則，只有應用端暴露指標
- traceId 僅單體、無分散式追蹤（spanId／`traceparent`）與結構化 JSON log

## 相關文件

- [`docs/notes.md`](docs/notes.md)：技術問答總筆記（Java／Spring 基礎、狀態機與樂觀鎖、稽核與隔離、Redis 快取與失效、SQL 效能實測、給付冪等與併發、容器化與 Compose、CI/CD 與 PR 流程、可觀測性與 JVM 排查、踩坑速查）
- [`docs/demo.md`](docs/demo.md)：3 分鐘／5 分鐘專案導覽講稿、Live Demo 指令與常見追問速查
