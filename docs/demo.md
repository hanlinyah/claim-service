# 專案導覽與 Demo 大綱（claim-service `v0.3.0`）

> 用途：3 分鐘／5 分鐘專案介紹講稿、Live Demo 指令與常見追問速查。
> 對應版本：`v0.3.0`（Java 21、Spring Boot 4.2、MySQL 8.4、Redis 7.4、63 支測試）。
> 練習方式：先照講稿講一次並錄音計時，再只看「時間＋關鍵字」重講；回答追問一律「先結論 → 再取捨 → 最後數據」。

---

## 1. 一句話定位與三個主軸

**一句話**：保險理賠案件後端服務，案件從建立、派案、審核到給付，重點在交易一致性、快取與可量測的效能，並附上容器化、CI 與可觀測性。

**三個主軸**（每個講稿都要出現）：

1. **金融 domain**：理賠流程（`SUBMITTED → UNDER_REVIEW → APPROVED → PAID`）、稽核與交易正確性。
2. **交易一致性**：狀態機、樂觀鎖、給付冪等（`Idempotency-Key`＋unique）、稽核與業務同交易。
3. **可量測的效能**：複合索引 129 ms → 3.49 ms、keyset 7.3 ms → 0.13 ms、63 支測試、10 threads 併發驗證。

---

## 2. 3 分鐘版本（目標 2:45–3:15）

### 時間配置

| 時間 | 段落 | 關鍵字 |
|---|---|---|
| 0:00–0:35 | 定位與架構 | 理賠生命週期、Spring Boot／MySQL／Redis、Controller → Service → Repository |
| 0:35–1:30 | 交易一致性 | 狀態機 409、`@Version` 樂觀鎖、給付冪等、10 threads、稽核同交易 |
| 1:30–2:10 | 快取與 SQL | cache-aside、TTL＋jitter、commit 後失效、降級 DB、`EXPLAIN ANALYZE` |
| 2:10–2:45 | 交付與觀測 | multi-stage Docker、Compose、healthcheck、graceful shutdown、CI、Prometheus／traceId、`jcmd` |
| 2:45–3:00 | 收尾 | `v0.3.0`、63 支測試、已知限制 |

### 講稿

**（0:00–0:35 定位與架構）**
「這是一個保險理賠案件的後端服務，案件生命週期是送件、審核、核准、給付到結案。技術棧是 Java 21、Spring Boot 4.2、MySQL 8.4 加 Flyway、Redis 7.4，用 Docker Compose 跑全棧。Controller 只處理 HTTP 語意，交易邊界都在 Service；查詢單筆走 cache-aside，給付走獨立的 `PayoutService`。」

**（0:35–1:30 交易一致性）**
「這個專案最花心思的是交易正確性。第一，狀態轉移集中在一張表，非法轉移回 409，可以窮舉測試。第二，派案用 `@Version` 樂觀鎖；10 個執行緒同時派案，只有 1 個成功，其餘 9 個拿到 409。第三，給付是冪等的：client 要帶 `Idempotency-Key`，`claim_payout` 有兩個 unique key——一個保證一案最多一筆給付，一個擋同 key 重複寫入。`PayoutService` 刻意不加 `@Transactional`，改用 `TransactionTemplate`，因為撞 unique 後交易已 rollback-only，必須在交易外重新查詢，才能判斷是『同 key 重放』回 200，還是『不同 key 重複給付』回 409。實測同 key 10 個執行緒全部拿到同一個 `payoutId` 跟 `paidAt`，不同 key 只有 1 個成功。稽核紀錄和業務更新在同一個交易，失敗就 rollback，不會留下錯誤紀錄。」

**（1:30–2:10 快取與 SQL）**
「讀取端用 cache-aside：key 是 `claim:v1:{id}`，TTL 5 分鐘加 0–60 秒 jitter，空值寫 `__NULL__` 防穿透，Redis 例外就記 metric 並降級查 DB；寫入是在交易 commit 之後透過事件刪 key，rollback 或 409 不會白刪。SQL 成效都用 `EXPLAIN ANALYZE` 實測：5 萬筆下複合索引 `(status, created_at)` 讓列表查詢從 129 毫秒降到 3.49 毫秒；深分頁 offset 7.3 毫秒，keyset 實測 0.13 毫秒，但列表 API 目前仍用 offset，keyset 只列在已知限制。」

**（2:10–2:45 交付與觀測）**
「交付面：multi-stage Dockerfile 讓最終 image 只有 JRE、約 356 MB，用 non-root 的 uid 1001 執行；Compose 有 healthcheck、readiness 不含 Redis，`mem_limit 512m` 加 `MaxRAMPercentage=75`，heap 上限 384 MiB，實際約 309 MiB，並用 graceful shutdown 收尾。CI 用 GitHub Actions，PR 跟 push `master` 都會跑 63 支測試，含 Testcontainers 的 MySQL 與 Redis。可觀測性有 `/actuator/prometheus`、histogram 跟自訂快取 counter，`TraceIdFilter` 把 `X-Trace-Id` 放進 MDC，log 跟回應都對得起來；也用 `jcmd` 跟 JFR 做過 JVM 排查演練。」

**（2:45–3:00 收尾）**
「目前是 `v0.3.0`，63 支測試綠，走過 5 個 PR 的 CI 流程。已知限制是沒有 CD 部署、沒有分散式追蹤，keyset 分頁也還沒上線。」

---

## 3. 5 分鐘版本（目標 4:40–5:20）

前 3 分鐘同上一版，在中間插入兩段各約 1 分鐘的深入內容，收尾多講取捨。

### 時間配置

| 時間 | 段落 |
|---|---|
| 0:00–0:30 | 定位與架構（同 3 分鐘版，略精簡） |
| 0:30–2:00 | 交易一致性＋**給付冪等深入**（下方 A 段） |
| 2:00–2:35 | 快取與 SQL（同 3 分鐘版） |
| 2:35–3:35 | 交付與 CI（multi-stage、Compose、graceful shutdown、Actions、PR 流程） |
| 3:35–4:35 | **可觀測性與 JVM 排查深入**（下方 B 段） |
| 4:35–5:00 | 取捨與已知限制（下方 C 段） |

### A 段：給付冪等深入（約 1 分鐘）

- **為什麼狀態機不夠**：狀態機只擋「已 `PAID`」，分不出「同一個請求重試」還是「第二個新請求」；前者要回相同結果、後者要 409，所以需要 `Idempotency-Key`。
- **為什麼 unique key 是兩個**：`uk_claim_payout_claim (claim_id)` 是一案一給付的最終防線，`uk_claim_payout_idem (claim_id, idempotency_key)` 讓同 key 重試不會寫第二筆；併發時由 DB 的 unique 仲裁贏家，不用自己加分散式鎖。
- **為什麼交易內先 insert payout**：讓 unique 最早決定贏家；後續改狀態、寫稽核、發快取失效事件都在同一交易，要嘛全成功、要嘛全 rollback。
- **為什麼重放要回第一次的 `paidAt`**：冪等要求結果一致；時間重算 client 無法對帳。Windows 的 `LocalDateTime.now()` 是 100ns 精度，MySQL `DATETIME(6)` 只到微秒，所以寫入前統一 `truncatedTo(ChronoUnit.MICROS)`。
- **為什麼不用悲觀鎖或 Redis 鎖**：單一 DB 的 unique 已能仲裁且最容易保證正確；Redis 鎖多了過期／腦裂問題，這個規模不需要。

### B 段：可觀測性與 JVM 排查深入（約 1 分鐘）

- **指標**：Micrometer 收指標，Prometheus registry 讓 `/actuator/prometheus` 可被 scrape；所有指標帶 `application="claim-service"` label。HTTP 開了 `percentiles-histogram`，才能算 P95／P99；沒開只有 count／sum／max。自訂 `claim.cache.requests{result=hit|miss|null_hit|redis_error}`，在 Prometheus 變成 `claim_cache_requests_total`。
- **traceId**：`TraceIdFilter` 是最早執行的 `OncePerRequestFilter`；外部 `X-Trace-Id` 要驗格式（防 CRLF log injection），沒有就產 32 碼 UUID；放進 MDC 並在回應 header 回傳，`finally` 移除避免執行緒池污染。取捨是沒有用 Micrometer Tracing：單體服務夠用、零額外依賴；多服務才需要 W3C `traceparent` 跟 spanId。
- **JVM 排查**：runtime 是 JRE image，沒有 `jcmd`／`jstack`，所以演練是在本機 JDK 跑 app jar：`jcmd VM.flags` 看 GC 與 heap、`GC.heap_info` 看 G1 使用量、`Thread.print` 等同 `jstack`（要看 locked synchronizers 加 `-l`）、`JFR.start duration=30s` 取得 368 KB 的飛行記錄。正式環境要用 JDK debug image、ephemeral container 或受保護的 Actuator threaddump 端點，不要為了工具把 JDK 塞進 production image。
- **CI 與 PR 流程**：`push`／`pull_request` 都只限 `master`，feature branch 靠 PR 跑 CI；`concurrency` 取消同 ref 舊 run、`permissions: contents: read` 最小權限、Surefire 報告用 `if: always()` 上傳。5 個 PR 都是 CI 綠才 merge。

### C 段：取捨與已知限制（約 25 秒）

- 列表仍是 offset 分頁，深頁面成本 O(offset)；keyset 量過有效但未實作。
- 沒有 CD、staging、coverage 門檻；CI 只做 build＋test。
- `/actuator/health` 目前 `show-details: always`、`/actuator/prometheus` 未認證，正式環境要收斂。
- 沒有分散式追蹤與集中式 log，traceId 只在單體內。
- 快取仍有讀寫競態窗口，最長靠 TTL 5 分鐘收斂，沒有 outbox 補償。

---

## 4. 白板／口述架構順序

1. 畫 Client → `TraceIdFilter` → `ClaimController`。
2. 從 Controller 拉三條線：`ClaimCacheService`（→ Redis）、`PayoutService`、`ClaimService`。
3. `ClaimService` 接 `ClaimAuditRepository`、`ClaimRepository`；`PayoutService` 接 `ClaimPayoutRepository`；三者都指向 MySQL。
4. 補上 `ClaimService` 發布 `ClaimChangedEvent` → `ClaimCacheEvictionListener` → 刪 Redis key。
5. 最後在旁邊補 `Actuator／Micrometer ← Prometheus scrape`。

---

## 5. Live Demo 指令（Git Bash）

> 示範前建議重置資料庫，讓新案件 id 從 1 開始：`docker compose down -v && docker compose up -d --build`。若已有資料，`id` 請用建立回應裡的 `data.id`。

```bash
# 1. 全棧與健康檢查
docker compose ps
curl.exe -s http://localhost:8080/actuator/health/readiness

# 2. 建立案件（帶 traceId，中文用 UTF-8 檔）
curl.exe -i -X POST http://localhost:8080/api/v1/claims \
  -H "Content-Type: application/json" \
  -H "X-Trace-Id: demo-create-0001" \
  --data-binary @http/create-claim.json

# 3. 查詢單筆兩次（第一次 miss、第二次 hit；再看自訂 counter）
curl.exe -s http://localhost:8080/api/v1/claims/1
curl.exe -s http://localhost:8080/api/v1/claims/1
curl.exe -s http://localhost:8080/actuator/metrics/claim.cache.requests

# 4. 狀態流轉：SUBMITTED → UNDER_REVIEW → APPROVED
curl.exe -i -X PATCH http://localhost:8080/api/v1/claims/1/status \
  -H "Content-Type: application/json" -H "X-Actor: adjuster-001" \
  -d '{"status":"UNDER_REVIEW"}'
curl.exe -i -X PATCH http://localhost:8080/api/v1/claims/1/status \
  -H "Content-Type: application/json" -H "X-Actor: adjuster-001" \
  -d '{"status":"APPROVED"}'

# 5. 給付（首次 200）
curl.exe -i -X POST http://localhost:8080/api/v1/claims/1/payout \
  -H "Idempotency-Key: demo-payout-001" -H "X-Actor: adjuster-001"

# 6. 同 key 重放（200，payoutId／paidAt 相同）
curl.exe -i -X POST http://localhost:8080/api/v1/claims/1/payout \
  -H "Idempotency-Key: demo-payout-001" -H "X-Actor: adjuster-001"

# 7. 不同 key（409 CLAIM_ALREADY_PAID）
curl.exe -i -X POST http://localhost:8080/api/v1/claims/1/payout \
  -H "Idempotency-Key: demo-payout-002" -H "X-Actor: adjuster-001"

# 8. 錯誤情境與 traceId 對照
curl.exe -i "http://localhost:8080/api/v1/claims?status=FOO" -H "X-Trace-Id: demo-bad-0001"
docker compose logs --tail 30 app | grep demo-bad-0001

# 9. Prometheus 指標
curl.exe -s http://localhost:8080/actuator/prometheus \
  | grep -E '^(jvm_memory_used_bytes|http_server_requests_seconds_count|claim_cache_requests_total)' \
  | head -20
```

Demo 時挑 3 個必看：**第 6 步重放**（同 `payoutId`／`paidAt`）、**第 7 步 409**、**第 8 步 traceId 對上 log**；其他有時間再展示。

---

## 6. 常見追問速查

| 追問 | 30 秒回答骨架 | 筆記 |
|---|---|---|
| 為什麼 `PayoutService` 不用 `@Transactional`？ | 撞 unique 後交易 rollback-only，要在交易外 catch 再查贏家，才能分辨同 key 重放或不同 key 409 | 第七節 Q42 |
| 同 key 重放為何欄位完全一樣？ | 直接回放既有 `claim_payout`；時間寫入前 `truncatedTo(MICROS)` 對齊 MySQL `DATETIME(6)` | 第七節 Q41 |
| 為什麼不靠狀態機擋重複給付？ | 狀態機分不出同請求重試與新請求；前者要 200 重放、後者要 409 | 第七節 Q39 |
| 為什麼稽核和業務同交易？ | 業務失敗不留假紀錄；用 `REQUIRES_NEW` 會出現主交易 rollback 但稽核留下的不一致 | 第三節 |
| Redis 掛掉會怎樣？ | 讀取例外記 `redis_error` 降級查 DB；readiness 不含 Redis，不算 not ready | 第四節、第九節 Q49 |
| 快取為什麼用刪除而不是更新？ | 避免雙寫順序造成舊值；commit 後刪 key，下次讀回源，失敗靠 TTL 保底 | 第五節 |
| 為什麼列表不改 keyset？ | 實測 0.13 ms 有效，但 API 契約（page 從 0 開始）與前端相容性成本；先列限制 | 第六節 Q35 |
| CI 為何 feature branch 新增 workflow 也能跑？ | `pull_request` 事件從 PR head branch 讀 workflow；`push` 則讀被 push 的 ref 再套 branch filter | 第十節 Q53 |
| traceId 為何不用 Micrometer Tracing？ | 單體零額外依賴即可；多服務需要 W3C `traceparent`、spanId 與取樣 | 第十一節 Q59、Q63 |
| 為什麼容器內沒有 `jcmd`？ | runtime 是 JRE；排查用本機 JDK／debug container／Actuator，image 保持小 | 第十一節 Q61 |
| 為什麼 `mem_limit 512m` 對 heap 是 384 MiB？ | `MaxRAMPercentage=75` × 512 MiB，留 25% 給非 heap；容器內 `UseContainerSupport` 讀 cgroup | 第九節 Q50 |
| 為什麼 graceful shutdown 期間收到 SIGTERM 還完成請求？ | exec-form entrypoint 讓 Java 是 PID 1；`server.shutdown=graceful` 25s，Compose `stop_grace_period: 30s` | 第九節 Q51 |
| 最大的限制是什麼？ | 沒有 CD／分散式追蹤、keyset 未上線、快取有競態窗口；下一階段先補部署與可觀測性 | README 已知限制 |

---

## 7. 排練檢查表

- [ ] 3 分鐘版計時落在 2:45–3:15（不看稿，只看時間＋關鍵字）
- [ ] 5 分鐘版計時落在 4:40–5:20
- [ ] 至少講出 4 個數字：129 ms → 3.49 ms、10 threads 併發、63 支測試、image 356 MB／heap 384 MiB
- [ ] Live Demo 指令在乾淨資料庫跑過一次（`docker compose down -v` 後重建）
- [ ] 被問到不會的題目，回答「目前沒做，我的判斷是…」而不是硬掰
- [ ] 結尾一定講一段已知限制與下一步
