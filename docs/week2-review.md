# Week 2 回顧（2026-12-10 ～ 12-16）

## 1. 完成清單

| 日 | 主題 | 產出 | commit |
|---|---|---|---|
| D8 | 狀態機、樂觀鎖 | `ClaimStatus` 轉換表、`version` 欄位（V3）、`PATCH /status`、409 映射 | `fd733cc`、`d034bb1` |
| D9 | 派案併發 | `POST /assign`、`assignee`（V4）、10 執行緒併發測試（35 支） | `0e79e89`、`8628741` |
| D10 | 稽核、交易邊界 | `claim_audit`（V5）、`X-Actor`、rollback 測試、隔離級別實驗（42 支） | `06abe94`、`24f46d5` |
| D11 | Redis 快取 | cache-aside、null sentinel、jitter TTL、降級、Micrometer（46 支） | `0b3bae8`、`7c2d938` |
| D12 | 快取失效 | `ClaimChangedEvent` + `AFTER_COMMIT` 刪 key、失效測試（51 支） | `e2d5c05`、`a6a0ce8` |
| D13 | 慢 SQL | 10k 資料、offset vs keyset、non-sargable、缺索引（51 支，無新程式） | `4ca48a5` |
| D14 | review | 本文件、README 更新、`v0.2.0` | 本次 |

測試數變化：31（W1）→ 35 → 42 → 46 → **51**。

## 2. 實際投入

| 日 | 計畫 | 實際 | 備註 |
|---|---|---|---|
| 12/10（四） | 2h | 2h | |
| 12/11（五） | 2h | 2h | |
| 12/12（六） | 5h | 4h | |
| 12/13（日） | 5h | 4h | |
| 12/14（一） | 2h | 2h | |
| 12/15（二） | 2h | 2h | |
| **合計** | 18h | **16h** | 目標區間 16–20h |

> 未達 16h 時，優先砍筆記整理，保留寫程式與測試。

## 3. 卡點與解法（本週最有價值的四個）

### 3.1 Boot 4 換成 Jackson 3，套件路徑全變

- **現象**：`ObjectMapper` import 不到、`JsonProcessingException` 不再被強制 catch
- **原因**：Spring Boot 4 預設 Jackson 3（`tools.jackson.*`），`com.fasterxml.jackson.databind` 根本不在 classpath
- **解法**：改用 `tools.jackson.databind.json.JsonMapper`；例外改接 unchecked 的 `tools.jackson.core.JacksonException`
- **學到**：升級大版號要先確認「BOM 實際帶了哪些 jar」，不要照舊範例寫

### 3.2 快取失效測試一直綠，因為事件根本沒觸發

- **現象**：`ClaimCacheInvalidationTest` 寫完後，刪 key 從未發生
- **原因**：測試方法加了 `@Transactional` → 交易由測試框架持有，`AFTER_COMMIT` 永遠等不到 commit；而即使 commit 了，`@Transactional` 也只回滾 MySQL，**不會回滾 Redis**
- **解法**：失效測試不加 `@Transactional`，自己清資料；`@BeforeEach` 清 `claim:v1:*`
- **學到**：交易相關的行為（事件、鎖、flush）不能用「包一層測試交易」來測

### 3.3 併發測試 flaky：只同步起跑不夠

- **現象**：10 執行緒一起跑，有時 0 個成功、有時 3 個成功
- **原因**：執行緒是「讀 → 改 → 寫」，若只同步起跑，先跑的執行緒可能已經 commit，後跑的就讀到新版本而不衝突
- **解法**：`CyclicBarrier` 卡在 `findById` **之後**、寫入**之前**，讓 10 個交易都拿到同一版本再一起寫
- **學到**：併發測試要控制的是「讀與寫之間」的順序，不是執行緒的啟動時間

### 3.4 慢 SQL 實驗的兩個反直覺結果

- **`FORCE INDEX` 反而更慢**：深分頁走 `created_at` 索引要回表 9,920 次（31.6ms），
  比全表掃描 + 排序（7.3ms）更貴；真正解法是 keyset 分頁（0.13ms）
- **實驗資料分佈會騙人**：10k 筆全在同一天，`DATE(created_at) = 今天` 與範圍條件的掃描量一樣；
  改查「昨天」才看出 10,000 列 vs 0 列
- **cursor 抓錯**：用自己推算的時間當 cursor，比表中最舊資料還舊 → 回 0 列，誤判成「keyset 沒用」
- **學到**：效能結論一定要有**對照組**與**可解釋的資料分佈**，否則只是在量雜訊

## 4. 技術債清單

| # | 項目 | 影響 | 預計處理 |
|---|---|---|---|
| 1 | 無角色與權限，`X-Actor` 可偽造 | 稽核不可信 | W3–W4 |
| 2 | 稽核無查詢 API、無保留政策 | 事故調查困難 | W4 |
| 3 | client 未帶 `expectedVersion` | 防不了「依舊畫面做決定」 | W4 |
| 4 | 換人／取消派案未實作 | 營運情境缺口 | W4 |
| 5 | 快取讀寫競態窗口仍在（延遲雙刪未做） | 短暫舊值，最長 5 分鐘 | W4 |
| 6 | 快取刪除失敗無補償（無 outbox） | 依賴 TTL 收敛 | W4 |
| 7 | 擊穿未處理（無 single-flight） | 熱門 key 回源風暴 | W4 |
| 8 | 列表未快取、offset 分頁深頁面慢 | 大資料量查詢慢 | W3 |
| 9 | `claimNo` 用 UUID | 不可排序、無業務語意 | W3 D15 |
| 10 | 無 Dockerfile、無 CI、無 OpenAPI | 無法自動化交付 | W3 D16–D19 |
| 11 | `DataIntegrityViolationException` 一律回 `DUPLICATE_CLAIM_NO` | 錯誤訊息不精確 | W4 |
| 12 | `docker-compose.yml` 密碼寫死、health 明細全開 | 正式環境風險 | W4 |

## 5. 技術重點自測（10 題）

先不看筆記，每題講 60–90 秒；講不出來的回頭看 `docs/tech-notes-w2.md` 對應章節。

- [ ] Q1 狀態機
- [ ] Q2 樂觀鎖
- [ ] Q3 併發測試
- [ ] Q4 派案與狀態機脫鉤
- [ ] Q5 稽核與交易邊界
- [ ] Q6 隔離級別與 lost update
- [ ] Q7 cache-aside 與快取三兄弟
- [ ] Q8 為什麼 commit 後才刪快取
- [ ] Q9 快取一致性與殘留競態
- [ ] Q10 慢 SQL 與 `EXPLAIN ANALYZE`

### Q1. 狀態機怎麼設計？非法轉移為什麼回 409？

用 `EnumMap<ClaimStatus, Set<ClaimStatus>>` 宣告合法轉移表，`ClaimStatus.canTransitionTo()` 判斷；
`Claim.transitionTo()` 只在合法時改狀態，非法就丟 domain 例外，由 `GlobalExceptionHandler` 轉成
`409 INVALID_STATUS_TRANSITION`。

- 用表而不是 `if/else`：規則集中一處、可單元測試窮舉、新增狀態只改一處
- 409 而非 400：請求格式正確，是**與目前資源狀態衝突**（`PAID` 不能再回 `SUBMITTED`）
- 狀態機是 domain 規則，不能只靠前端或 DB constraint 擋

### Q2. `@Version` 樂觀鎖怎麼運作？衝突怎麼變 409？

Hibernate 在 `UPDATE` 時加上 `WHERE id = ? AND version = ?`，並把 `version + 1`。
受影響列數為 0 → 丟 `ObjectOptimisticLockingFailureException` → 例外處理器轉
`409 CONCURRENT_UPDATE`。

- 進版時機是 **flush**，不是呼叫 setter；所以要 `flush` 後才能回傳 DB 的版本號
- 優點：不鎖資料列、適合衝突少的場景；缺點：衝突時要重試（本專案目前請 client 重讀）
- 它防「同時寫」，不防「用舊畫面做的決定」——那需要 `expectedVersion` 或 ETag

### Q3. 10 個執行緒的併發測試怎麼保證 1 成功 9 失敗？

`TransactionTemplate` + `CyclicBarrier(10)`：

1. 每個執行緒開自己的交易，先 `findById` 拿到同一版本
2. 在 `barrier.await()` 卡住，等 10 個都讀完
3. 一起寫入 → 只有 1 個 `UPDATE` 影響 1 列，其餘 9 個版本不符

- 測試方法**不能**加 `@Transactional`，否則全部執行緒共用一個交易，鎖與版本都不真實
- 斷言成功數 = 1、`ObjectOptimisticLockingFailureException` = 9
- 用 `ExecutorService` 收結果，`future.get()` 才拿得到例外

### Q4. 為什麼派案不直接改狀態？

派案只設 `assignee`，狀態由狀態機管理。若派案順手把 `SUBMITTED` 改成 `UNDER_REVIEW`，
就出現兩條都能改狀態的路徑，規則會分岔、稽核也難解釋。

- 派案前置條件：`status = SUBMITTED` 且 `assignee` 為空
- 重複派案 → `409 CLAIM_ALREADY_ASSIGNED`；狀態不符 → `409 CLAIM_NOT_ASSIGNABLE`
- 面試講法：**一個欄位只有一個擁有者**，責任邊界清楚才好維護

### Q5. 稽核為什麼和業務寫在同一個交易？什麼時候才用 `REQUIRES_NEW`？

同交易（預設 `REQUIRED`）→ 業務 rollback 時稽核一起消失，不會留下「沒發生過的紀錄」。
稽核描述的是**已成立的事實**，不是嘗試紀錄。

- 用 `REQUIRES_NEW` 的時機：需要保留「失敗的嘗試」（登入失敗、風控拒絕、外部呼叫失敗）
- 稽核表不加 FK：稽核要長期保留，不該被案件刪除卡住
- 併發寫入同一案件時，稽核也在同一交易 → 版本衝突時整包 rollback，紀錄與事實一致

### Q6. RU / RC / RR 差別？lost update 怎麼發生？

- **RU**：讀得到未提交資料（dirty read）
- **RC**：每條語句拿新快照 → 同一交易兩次讀可能不同（non-repeatable read）
- **RR**（MySQL 預設）：交易內第一次讀建立快照，之後都讀快照（consistent read）
- 一般 `SELECT` 是快照讀；`SELECT ... FOR UPDATE`、`UPDATE`、`DELETE` 是 **current read**，看最新已提交版本

lost update：兩個交易都讀到 version=1，各自寫回 → 後寫的蓋掉先寫的。
RR 的快照讀**不會**阻止這件事，要靠樂觀鎖（版本比對）或悲觀鎖（`FOR UPDATE`）。

### Q7. cache-aside 的讀取路徑？快取三兄弟怎麼防？

讀：先讀 Redis → 命中回傳；未命中查 DB → 寫回 Redis 並回傳。

- **穿透**：查不存在的資料，每次都打 DB → 寫 `__NULL__` 佔位（TTL 30 秒）
- **雪崩**：大量 key 同時過期 → TTL 加 0–60 秒 jitter
- **擊穿**：單一熱 key 過期瞬間湧入 → single-flight／邏輯過期（本專案未做）

另外：Redis 例外要**降級回 DB**（記 `redis_error`），快取掛掉不該讓讀取全掛。

### Q8. 為什麼是「commit 後才刪快取」，而且要刪不要更新？

- 交易內刪：rollback 就白刪；而且刪完可能被併發讀用**舊資料**補回快取
- commit 後刪：DB 已定案，之後的讀一定回源到新值
- `@TransactionalEventListener(phase = AFTER_COMMIT)`：交易成功才執行，rollback／409 不刪
- **刪而不是更新**：更新快取會引入雙寫順序問題（誰先誰後都可能不一致）；刪掉讓下次讀自然回源

### Q9. 刪快取就保證一致嗎？殘留的競態窗口是什麼？

不保證。經典窗口：

1. 讀執行緒 cache miss，從 DB 讀到舊值
2. 寫執行緒更新 DB、commit、刪快取
3. 讀執行緒才把**舊值**寫回快取 → 舊值又活到 TTL 結束

解法：延遲雙刪、版本號／邏輯過期、或 outbox + binlog 補償。
本專案的取捨是**接受最長 5 分鐘的收斂**，用 TTL 當保底，並在 README 列為已知限制。

### Q10. 慢 SQL 怎麼查？offset 分頁與 non-sargable 怎麼解？

1. `EXPLAIN ANALYZE` 看**實際**列數與時間，不只看估計
2. 警訊：`type=ALL`、`Using filesort`、`Using temporary`、actual rows 遠大於回傳列數
3. 深分頁 `OFFSET 9900` 成本 O(offset)：7.3ms → keyset（`WHERE created_at < ? OR (= ? AND id < ?)`）0.13ms
4. 函式包住欄位（`DATE(created_at) = ?`）→ 索引失效，改寫成範圍條件
5. 有索引仍慢 → 看回表次數；本例 `FORCE INDEX` 反而 31.6ms，比全表掃描更慢

## 6. Week 2 demo（3 分鐘講法）

> 目標：讓聽的人 3 分鐘內知道「這個系統解決了什麼難題」。

**0:00–0:30 問題**
理賠案件會有多個角色同時操作：客服送件、主管派案、理賠員審核。
如果沒有併發控制與稽核，就會出現「兩人同時處理同一案」「狀態被亂改」「事後查不到誰改的」。

**0:30–1:30 三個關鍵設計**
1. 狀態機集中在 `ClaimStatus` 轉換表，非法轉移回 409；狀態只有一條修改路徑
2. 派案用樂觀鎖（`@Version`），10 執行緒併發測試證明「只有 1 個成功、9 個衝突」
3. 稽核與業務同交易，rollback 不留紀錄；`X-Actor` 記錄操作者

**1:30–2:20 讀取加速**
`GET /claims/{id}` 走 cache-aside（Redis，TTL 5 分鐘 + jitter、null sentinel 防穿透、Redis 掛掉降級 DB）；
寫入後用 `AFTER_COMMIT` 事件刪 key，rollback 與 409 不刪。

**2:20–3:00 驗證方式**
51 支測試（單元／整合／併發／快取失效）、Testcontainers 起真 MySQL 與 Redis、
`EXPLAIN ANALYZE` 的 before／after（offset 7.3ms → keyset 0.13ms）。

> 收尾一句：「這個專案每一項設計都有對應的測試或量測數據，而不只是『看起來會動』。」

## 7. 一句話總結

> 「這週學到的是**把模糊的直覺換成可驗證的機制**——樂觀鎖把『應該不會撞』變成版本比對，
> `AFTER_COMMIT` 把『應該會刪到』變成交易階段保證，`EXPLAIN ANALYZE` 把『應該比較快』變成 7.3ms vs 0.13ms。」
