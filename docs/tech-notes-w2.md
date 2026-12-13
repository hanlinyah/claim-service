# Week 2 技術重點（claim-service）

> 用法：每題先不看筆記、用自己的話講 60–90 秒，再對照「關鍵字」。講不出來的做記號，隔天再講一次。
> 本檔隨 W2 進度累積：D9 派案競態與鎖、D10 稽核與隔離級別、D11 Redis 快取、D12 快取失效、D13 慢 SQL。

---

## D9：派案競態與鎖

### Q1. 為什麼派案不直接改狀態？

**60 秒版**

- 派案（assign）只設定 `assignee`；案件狀態仍由 `ClaimStatus` 狀態機管理。
- 規則：只有 `SUBMITTED` 且 `assignee` 為 `null` 的案件可以派案；派案後 `assignee` 不可覆寫。
- 若派案順便把狀態改成 `UNDER_REVIEW`，`PATCH /status` 也能走同一條路，兩條路徑重疊，權限、稽核、測試都要維護兩份。
- 本專案：派案後 `status` 仍是 `SUBMITTED`，回應的 `version` 從 0 變 1，代表確實寫入 DB。
- 現實語意：主管先派案，理賠員之後才開始審核；「派給誰」和「進行到哪」是兩個維度。

**追問**

- 已派案可以換人嗎？→ 目前回 409；換人應是獨立的 reassign 用例，需記錄原指派人与原因。
- 派案後可以取消嗎？→ 需要 unassign 用例，且要定義哪些狀態允許取消。
- 誰能派案？→ 目前沒有權限模型；正式系統要角色（例如主管）＋稽核紀錄。
- `assignee` 為什麼不用關聯表？→ 目前是單一指派、無人員主檔；若需要「一人多案、案件歷程」再正規化。

**地雷**

- 把「派案」和「開始審核」當成同一件事。
- 用 `status` 欄位兼任「有沒有指派」，造成狀態爆炸。

---

### Q2. `@Version` 樂觀鎖怎麼運作？什麼時候進版？

**60 秒版**

- Entity 欄位加 `@Version Long version`；Hibernate 在 **flush** 時產生：

```sql
UPDATE claim
SET assignee = ?, version = version + 1
WHERE id = ? AND version = ?
```

- 影響 1 列 → 成功；影響 0 列 → 版本已被別人改掉，Hibernate 丟 `OptimisticLockException`，Spring 轉成 `ObjectOptimisticLockingFailureException`，本專案回 409 `CONCURRENT_UPDATE`。
- **遞增發生在 flush，不是呼叫 setter 時**。所以 service 要 `flush()` 之後再組 DTO，回應的 `version`、`updatedAt` 才是 DB 的結果。
- 本專案 `assign` 與 `changeStatus` 都走「`findById` → 改狀態 → `flush()` → map DTO」。

**追問**

- 為什麼不用 `synchronized`？→ 只保護單一 JVM；多節點、多執行個體無效，且會讓交易變長。
- 兩個交易改不同欄位會衝突嗎？→ 會，版本是整列的；這是樂觀鎖的粗粒度代價。
- 悲觀鎖差在哪？→ `SELECT ... FOR UPDATE` 先拿資料列鎖，第二個請求會**等**，不是失敗。
- 重試要放哪一層？→ 由呼叫端（API client 或上層服務）重讀最新版本後重試；重試要有次數上限與 backoff。

**地雷**

- 以為呼叫 `save()` 或改完欄位就會進版（要 flush／commit）。
- 把 `@Version` 說成「分散式鎖」——它只保護同一個資料庫的同一列。

---

### Q3. 悲觀鎖、樂觀鎖、Redis 分散式鎖怎麼選？

**60 秒版**

| 面向 | 悲觀鎖 | 樂觀鎖 | Redis 分散式鎖 |
|---|---|---|---|
| 機制 | `SELECT ... FOR UPDATE` | `version` 欄位＋條件式 UPDATE | `SET key token NX PX ttl`＋Lua 解鎖 |
| 衝突時 | 等待（block） | 立刻失敗，回 409 | 立刻失敗，回 409／重試 |
| 吞吐 | 低（同一列序列化） | 高（衝突少時） | 中（多一次 Redis round trip） |
| 適用 | 衝突高、交易短、單一 DB | 衝突低、讀多寫少、單一 DB | 跨服務、跨資源、無法用 DB 鎖 |
| 失敗模式 | 鎖等待逾時、死鎖 | 版本衝突，需重試 | 鎖過期、誤刪、時鐘／腦裂 |
| 本專案 | 未使用 | 派案、狀態變更 | 預留給跨服務情境 |

- 選型順序：**同一個 DB 內先用 DB 的鎖**；只有「跨服務／跨資源」才考慮 Redis。
- 悲觀鎖適合「碰撞頻繁、交易很短」；樂觀鎖適合「碰撞少、讀多寫少」。
- Redis 鎖的必要細節：`SET NX PX` 一次完成「不存在才設定＋過期」；value 放隨機 token；解鎖用 Lua 先比對 token 再刪，避免解到別人的鎖；TTL 防持有者崩潰造成死鎖；長交易需要 watchdog 續期。
- Redis 鎖**不能取代** DB 的唯一鍵、版本欄位或交易；它只降低跨行程同時執行的機率。

**追問**

- 為什麼解鎖要 token？→ 避免 A 的鎖過期後被 B 拿到，A 卻把 B 的鎖刪掉。
- 為什麼解鎖要用 Lua？→ 「比對＋刪除」必須原子，否則比對完、刪除前可能被別人取走。
- TTL 太短／太長？→ 太短：工作沒做完鎖就過期；太長：持有者崩潰後其他人等太久。
- Redlock 一定安全嗎？→ 多節點可降低單點失效，但仍依賴時鐘與網路假設，學術與工程界仍有爭議；能用 DB 約束解決就不要靠它。

**地雷**

- 用 Redis 鎖保護「單一 DB 交易」——多繞一圈，還沒有 DB 交易的一致性。
- 忘記 TTL，或解鎖不比對 token。
- 說「樂觀鎖一定比悲觀鎖快」——要看衝突率與重試成本。

---

### Q4. 10 個執行緒的併發測試怎麼寫才穩定？

**60 秒版**

- 目標：10 個執行緒同時派案同一張案件，**只有 1 個成功、9 個版本衝突**。
- 三個坑：
  1. **測試方法不能加 `@Transactional`**：seed 資料未 commit，其他執行緒的交易看不到，會變成 `NoSuchElementException`。
  2. **只讓執行緒「同時起跑」不夠**：`CountDownLatch` 只同步開始，不保證「都讀完才寫」；晚讀到的執行緒會看到已進版，導致 2 個以上成功。
  3. **連線池**：每個交易在 barrier 等待時都握著一條連線；10 個執行緒需要至少 10 條（Spring Boot 預設 Hikari 上限就是 10）。
- 正確做法：每個執行緒用 `TransactionTemplate` 開交易，`findById` 之後才 `CyclicBarrier.await()`，確保全數讀到 `version=0`，再 `assignTo`＋`flush()`。
- MySQL 角度：`SELECT` 在 REPEATABLE READ 下建立快照；`UPDATE ... WHERE version = 0` 是 current read，會看最新已 commit 的資料，所以只有第一個成功。
- 例外要分類：只把 `ObjectOptimisticLockingFailureException` 算衝突，其他例外單獨收集，避免把逾時或 SQL 錯誤誤判成衝突。

**追問**

- 為什麼不直接呼叫 `claimService.assign`？→ service 內部的 `findById` 與 `flush` 之間沒有 hook 可以放 barrier；service 路徑另由 API 測試覆蓋，這裡驗證的是同一組 JPA 操作。
- 為什麼不使用 `@DirtiesContext`？→ 容器與 context 共用較快；測試資料用隨機 `claimNo` 避免衝突。
- 可以測悲觀鎖版本嗎？→ 可以，把 barrier 放在 `SELECT ... FOR UPDATE` 之後，結果會是「1 成功、9 個讀到已派案後回 409」，而不是版本例外。

**地雷**

- 只用 start latch 就宣稱「已驗證併發」。
- 在測試方法加 `@Transactional`，或把任何例外都算成衝突。
- 把連線池調小卻沒同步調整執行緒數，測試卡死。

---

### Q5. 樂觀鎖防不了什麼？

**60 秒版**

- 樂觀鎖只防「**同時**寫入同一列」的 lost update。
- 防不了 **stale decision**：使用者早上看到 `SUBMITTED`，下午才按核准；伺服器每次都讀最新狀態，若已變成 `UNDER_REVIEW`，照樣核准成功。要做到「根據我看到的版本才能改」，API 要收 `If-Match` 或 body 帶 `expectedVersion`，service 比對後才放行。
- 防不了 **重試風暴**：衝突時若無上限地自動重試，會把 DB 打更慘；要 backoff＋jitter＋次數上限。
- 防不了 **非冪等副作用**：例如給付金流，重試可能重複付款；需要冪等鍵（D15）。
- 防不了 **跨服務一致性**：需要 outbox／saga 等模式，不是單一 DB 的版本欄位能處理。

**追問**

- 409 對 client 的意義？→ 「你的請求沒有套用，請重讀最新資源再決定」；不是 500，也不該無限重試。
- 什麼時候適合用條件式 UPDATE？→ 高衝突、命令式操作、可接受回傳受影響列數；例如 `UPDATE ... WHERE assignee IS NULL`。缺點是繞過 entity 的 `@PreUpdate` 與 domain guard，`updated_at` 要自己設。

條件式 UPDATE 範例：

```sql
UPDATE claim
SET assignee = ?, version = version + 1, updated_at = ?
WHERE id = ? AND assignee IS NULL AND status = 'SUBMITTED'
```

受影響 1 列 → 成功；0 列 → 已被派案或狀態不符，回 409。少一次 `SELECT`、不靠例外控制流程，但生命週期回呼與業務規則要自己補。

**地雷**

- 把 409 當成 500，或無限量自動重試。
- 以為有 `@Version` 就不需要冪等鍵。
- 用樂觀鎖處理「跨服務」的資源競爭。

---

## D9 實測

| 項目 | 結果 |
|---|---|
| 測試總數 | 35 支全綠 |
| 併發測試 | 10 threads → 1 成功、9 個 `ObjectOptimisticLockingFailureException` |
| 最終狀態 | `assignee` 為唯一成功者、`version = 1` |
| 派案 API | `POST /api/v1/claims/{id}/assign`，重複派案 409 `CLAIM_ALREADY_ASSIGNED` |
| 狀態機 | 派案不改變狀態；仍由 `PATCH /api/v1/claims/{id}/status` 管理 |

---

## D10：稽核、交易邊界與隔離級別

### Q1. 為什麼稽核要和業務寫在同一個交易？

**60 秒版**

- 業務更新與稽核 insert 都在同一個 `@Transactional`：commit 一起成功、rollback 一起消失。
- 不會出現「狀態改了但沒紀錄」或「狀態沒改、稽核卻說改了」。
- 用 `REQUIRES_NEW` 會**掛起外層交易**、讓稽核獨立 commit；後續步驟失敗時，反而留下與事實不符的紀錄。
- 例外：若合規要求「失敗也要留紀錄」，應另建失敗事件／outbox，而不是把成功路徑的稽核切成獨立交易。
- 本專案：`changeStatus`／`assign` 先改 entity、`flush()`，再 `claimAuditRepository.save(...)`，全部在同一個交易。

**追問**

- `REQUIRED` 與 `REQUIRES_NEW` 差在哪？→ `REQUIRED` 加入現有交易；`REQUIRES_NEW` 掛起外層、開新交易、獨立 commit。
- 同交易內寫入順序重要嗎？→ 原子性由交易保證；順序影響鎖與可見性，但不影響 all-or-nothing。
- 稽核表要不要 FK？→ 不一定要。稽核要長期保留，FK 會讓案件刪除受限；用 `claim_id` + index，參照完整性由應用維護。
- `actor` 從哪來？→ 目前是 `X-Actor` header（預設 `system`），正式系統接 `SecurityContext` 的 principal。

**地雷**

- 把稽核寫在交易外（或 `REQUIRES_NEW`）還說有原子性。
- 稽核表允許 UPDATE／DELETE；稽核應該是 append-only。

---

### Q2. 怎麼測交易 rollback？

**60 秒版**

- 測試方法**不加** `@Transactional`：測試自己的交易還沒結束，無法觀察「rollback 後的狀態」。
- 用 `TransactionTemplate` 開交易 → 呼叫 service（`REQUIRED` 加入）→ 故意丟例外 → template 回滾。
- 斷言三件事：`claim.status` 回到原值、`version` 沒進版、`claim_audit` 0 筆。
- 這支測試會抓到：service 把稽核改成 `REQUIRES_NEW`、或把稽核寫到交易外。
- 反向再測 commit：`status` 已變、`version = 1`、稽核 1 筆。

**追問**

- 為什麼不用 mock 讓 audit save 丟例外？→ 可以，但 `TransactionTemplate` + 真 DB 更接近 production，也不用替換 bean（避免 context 分裂）。
- 例外類型要斷言嗎？→ 至少斷言例外往外丟、後續讀到舊值；比對訊息容易耦合。
- 為什麼 `flush()` 在稽核之前？→ 讓 `version`／`updatedAt` 先回填，回應才是 DB 的結果；原子性不受影響。

**地雷**

- 在 `@Transactional` 測試裡斷言「rollback 後沒資料」。
- 只驗證 claim 回滾，沒驗證 audit（或反之）。

---

### Q3. 隔離級別與 MVCC

**60 秒版**

| 級別 | Dirty read | Non-repeatable read | Phantom | InnoDB 行為 |
|---|---|---|---|---|
| `READ UNCOMMITTED` | 可能 | 可能 | 可能 | 非鎖定讀，可能讀到未 commit |
| `READ COMMITTED` | 不會 | 可能 | 可能 | 每條 SELECT 建新 snapshot |
| `REPEATABLE READ`（預設） | 不會 | 不會 | 一般 SELECT 不會 | 第一次 SELECT 建 snapshot；加鎖讀是 current read |
| `SERIALIZABLE` | 不會 | 不會 | 不會 | 一般 SELECT 隱式加 shared lock |

- MVCC：undo log + read view；RR 的交易看到的是「第一次讀取時的快照」。
- **current read**：`SELECT ... FOR UPDATE`、`UPDATE`、`DELETE` 讀最新已 commit 資料，搭配 next-key lock 防範圍插入。
- 本機實測：RC 第二次 SELECT 由 10 → 20；RR 第二次仍 10，commit 後才 20；RR 的 `COUNT(*)` 仍 1，但 `FOR UPDATE` 看到 2 列。

**追問**

- 為什麼 RR 的一般 SELECT 沒有 phantom？→ 快照讀、不加鎖；不是靠 next-key lock。
- Phantom 什麼時候會出現？→ 加鎖讀／更新時，或 RC 下的重複查詢。
- Gap lock 是什麼？→ next-key lock = record lock + gap lock，阻止其他交易在範圍內插入。
- 隔離級別越高越好嗎？→ 不；鎖與 undo 成本、deadlock 機率都上升。

**地雷**

- 說「RR 完全沒有 phantom」——只對一致讀成立。
- 把 MVCC 說成「每個交易複製一份資料」。

---

### Q4. Lost update 怎麼發生、怎麼解？

**60 秒版**

- 兩個交易都讀到 10，各自計算 11，先後寫回 11；兩邊都成功，但只加了一次。
- 解法：
  1. 原子 SQL：`UPDATE ... SET v = v + 1`（DB 用 current read）
  2. `SELECT ... FOR UPDATE`（悲觀鎖）
  3. `@Version`（樂觀鎖，衝突回 409）
- 選型看衝突率與重試成本；跨服務才考慮 Redis 鎖。

**追問**

- 為什麼 `v = v + 1` 不會 lost update？→ 讀與寫在同一條 SQL，由 DB 在 current read 上計算。
- 樂觀鎖與悲觀鎖怎麼選？→ 衝突低選樂觀（不 block）；衝突高、交易短選悲觀。
- 隔離級別能解決嗎？→ 不能取代應用層的 read-modify-write 保護；RR 只保證快照一致。

**地雷**

- 用「先 SELECT 再 UPDATE」處理計數／餘額，卻沒有鎖或版本。
- 以為提高隔離級別就自動解決 lost update。

---

## D10 實測

| 實驗 | 設定 | 觀察 |
|---|---|---|
| Dirty read | `READ UNCOMMITTED` | A 看到 B 未 commit 的 99；B rollback 後回到 10 |
| Non-repeatable read | `READ COMMITTED` | 同交易第二次 SELECT 由 10 → 20 |
| 快照 | `REPEATABLE READ` | 第二次仍 10；commit 後才 20 |
| Phantom | `REPEATABLE READ` | 一般 `COUNT(*)` 仍 1；`FOR UPDATE` 看到 2 列 |
| Lost update | `READ COMMITTED` | 兩個交易都寫 11，最終 11（少加一次） |
| 測試 | 全專案 | 42 支全綠；rollback 後 claim 與 audit 皆為 0 筆 |

---

## D11：Redis cache-aside 與快取三兄弟

### Q1. cache-aside 的讀取路徑怎麼設計？

**60 秒版**

- 讀：Redis `GET claim:v1:{id}` → hit 直接回；miss 查 DB → 寫回 Redis（設 TTL）→ 回。
- key 帶 `v1`：DTO 結構一改就升版，避免舊 JSON 反序列化失敗。
- 值存 `ClaimResponse` 的 JSON 字串（`StringRedisTemplate`）。
- TTL = 5 分鐘 + 0–60 秒隨機 jitter；避免大量 key 同時過期。
- Redis 故障：catch `DataAccessException` → 記 `redis_error` → 直接查 DB。快取是加速器，不是 source of truth。
- 封裝在 `ClaimCacheService`：Controller 的 GET 走它，`ClaimService` 完全不知道快取存在。
- 指標：`claim.cache.requests{result=hit|miss|null_hit|redis_error}`。

**追問**

- 為什麼不把快取寫進 `ClaimService.getById`？→ 讀取加速與 domain 邏輯分開；`ClaimService` 也被寫入路徑呼叫，混進去會讓快取語意不清楚。
- 為什麼用 cache-aside 而不是 write-through？→ 按需載入、實作簡單、快取層故障不影響寫入；代價是第一次一定 miss。
- 為什麼不用 `@Cacheable`？→ 可以，但 null 快取、TTL jitter、降級、metric 都要自訂；先手寫看清楚每個分支。
- Jackson 3：Boot 4 用 `tools.jackson.*`，`ObjectMapper`／`JsonMapper` 都在 `tools.jackson.databind`；`JsonProcessingException` 已改成 unchecked 的 `JacksonException`。

**地雷**

- 把快取當資料來源，Redis 掛掉就整個 API 500。
- key 沒有版本或 namespace，改 DTO 後舊資料反序列化失敗。

---

### Q2. 快取穿透（penetration）怎麼防？

**60 秒版**

- 穿透：查「不存在」的 id，DB 永遠沒有、快取永遠 miss，每次都打 DB；惡意輪詢會直接打爆 DB。
- 本專案：DB 回 `ClaimNotFoundException` 時，寫入 `__NULL__` sentinel，TTL 30 秒；下次同 id 直接回 404。
- sentinel 要短 TTL：真的建立資料時，最多 30 秒後就能查到。
- 其他做法：Bloom filter（先擋不存在 id）、介面層 rate limit／WAF、參數格式驗證。
- sentinel 只防「同一個 id 重複查」；攻擊者每次換新 id 仍會 miss，所以還需要 rate limit。

**追問**

- 為什麼不存空物件？→ 空物件會讓「不存在」與「存在但空」難分辨；sentinel 語意明確。
- 為什麼不用 `SETNX`？→ 這裡是讀取路徑，直接 `SET ... EX` 即可。
- 快取 null 會不會造成不一致？→ 30 秒內若真的新建同 id（id 由 DB 產生，機率低），可接受。

**地雷**

- 快取 null 但 TTL 設 5 分鐘，新建資料後長時間 404。
- 只靠 sentinel，沒有 rate limit，仍被大量不同 id 打穿。

---

### Q3. 快取雪崩（avalanche）怎麼防？

**60 秒版**

- 雪崩：大量 key 在同一時間過期（或 Redis 重啟），所有請求同時回 DB。
- 本專案：TTL 加 0–60 秒 jitter，把過期時間打散。
- 其他做法：多層快取（local + Redis）、Redis 叢集／哨兵、DB 限流與斷路器、快取預熱。
- jitter 只解決「同時過期」，不解決「Redis 整個掛掉」；後者要靠降級與容量規劃。

**追問**

- jitter 放前端還是後端？→ 寫入快取時就決定 TTL（後端），不要讓 client 決定。
- TTL 越長越好嗎？→ 越長越省 DB，但越不新鮮；要跟一致性需求一起看。

**地雷**

- 所有 key 都用固定 5 分鐘 TTL，整批同時過期。
- 以為 jitter 可以取代降級機制。

---

### Q4. 快取擊穿（breakdown）是什麼？

**60 秒版**

- 擊穿：**單一熱門 key** 過期瞬間，大量併發請求同時 miss，全部回 DB。
- 解法：single-flight／mutex（只有一個請求回 DB，其他等結果）、邏輯過期（value 內放到期時間，背景非同步更新）、熱 key 不設 TTL。
- 與雪崩差別：雪崩是「很多 key 同時過期」，擊穿是「一個熱 key 過期」。
- 本專案 D11 尚未處理；目前靠 TTL 5 分鐘 + DB 可承受。

**追問**

- 為什麼不能用 `synchronized`？→ 多實例無效；要用 Redis `SET NX` 或分散式鎖。
- 邏輯過期會不會讀到舊值？→ 會，但換來不阻塞；適合可容忍短暫舊值的資料。

**地雷**

- 把擊穿與雪崩混為一談。
- 用 JVM 鎖處理跨實例的熱 key。

---

### Q5. 快取與 DB 的一致性怎麼談？

**60 秒版**

- cache-aside 的寫入順序：**先更新 DB、再刪快取**（不是更新快取）。
- 先刪快取再更新 DB：刪完到更新完成之間，其他請求會把舊值載回快取，留下長時間舊資料。
- 刪快取失敗：可重試、延遲雙刪（更新後延遲幾百 ms 再刪一次）、或用 outbox／binlog 補償。
- 本專案 D11 還沒做失效：`PATCH`／`assign` 後 GET 最長 5 分鐘可能讀到舊值，這是已知限制，D12 補。
- 讀寫競態：更新 DB → 刪快取 → 另一個讀請求在「刪除前」讀到舊 DB 並在「刪除後」寫回快取，仍可能短暫舊值；延遲雙刪可降低窗口。

**追問**

- 為什麼是刪快取而不是更新快取？→ 更新快取要處理併發寫入順序，刪除讓下次讀自然回源。
- 可以接受最終一致嗎？→ 看業務；案件查詢通常可接受秒級～分鐘級舊值，但給付金額不行。
- 多實例有差嗎？→ 刪的是 Redis 共享 key，多實例一致；若是 local cache 就要另外處理。

**地雷**

- 「先刪快取再寫 DB」還說保證一致。
- 寫入後只在單一實例清 local cache。

---

### Q6. 怎麼測試快取？

**60 秒版**

- Testcontainers 同時起 MySQL 與 Redis；`@ServiceConnection` 自動注入連線資訊，不用手寫 `@DynamicPropertySource`。
- 測 hit／miss 用 Micrometer counter 的**差值**，不要斷言絕對值（同 context 的測試會累加）。
- 測 TTL：`getExpire` 落在 295–361 秒（300 + jitter）。
- 測穿透：第二次查不存在 id 要走 `null_hit`，且 Redis 值是 `__NULL__`、TTL ≤ 30 秒。
- 測壞資料：手動塞 `{broken-json`，驗證被刪除並回源重寫。
- **陷阱**：`@Transactional` 測試只回滾 MySQL，不會回滾 Redis；測試前要清 `claim:v1:*`，否則測試順序會影響結果。

**追問**

- 為什麼 counter 用差值？→ `MeterRegistry` 是 context 級別，測試之間會共用。
- 為什麼不 mock Redis？→ 快取行為（TTL、sentinel、序列化）就是重點，mock 掉就測不到。
- `@ServiceConnection` 對 `GenericContainer` 有效嗎？→ 有效，Boot 用 image repository（`redis`）比對；用 `com.redis:testcontainers-redis` 的 `RedisContainer` 則是型別比對。

**地雷**

- 只測「有寫入 Redis」，沒測 TTL、sentinel、壞資料。
- 在 `@Transactional` 測試裡假設 Redis 會跟著回滾。

---

## D11 實測

| 項目 | 結果 |
|---|---|
| 測試總數 | 46 支全綠 |
| hit／miss | 第二次 GET：miss +1、hit +1 |
| 穿透 | 不存在 id 第二次回 404；`__NULL__`、TTL ≤ 30 秒 |
| TTL | 295–361 秒（300 + 0–60 jitter） |
| 壞資料 | 塞 `{broken-json` → 自動刪除並回源，重新寫入含 `claimNo` |
| Redis 故障 | 設計為記 `redis_error` 並 fallback DB（未做 Chaos 測試） |
| 測試容器 | MySQL 8.4 + Redis 7.4；`RedisContainer`（`com.redis:testcontainers-redis:2.2.4`）+ `@ServiceConnection` |

> 已知限制：寫入路徑尚未失效快取（D12）；熱 key 擊穿未處理；列表查詢未快取。

---

## D12：快取失效與一致性

### Q1. 寫入後為什麼是「刪快取」而不是「更新快取」？

**60 秒版**

- cache-aside 的寫入順序：**先更新 DB，commit 後再刪快取**。
- 不更新快取的原因：兩個併發寫入的「更新快取」順序可能跟 DB commit 順序相反，留下舊值；刪除則讓下一次讀自然回源，沒有排序問題。
- 為什麼不能「先刪快取再更新 DB」：刪完到 DB 更新完成之間，其他讀請求會 miss、讀到舊 DB 值，再把舊值寫回快取，造成更長的舊資料窗口。
- 刪除失敗時：交易已 commit，不能回滾；記 warn，靠 TTL（5 分鐘）保底，必要時重試或 outbox／binlog 補償。
- 刪除不是「保證一致」，只是把不一致窗口縮到最短（通常毫秒級）。

**追問**

- 更新快取會怎樣？→ 兩個寫入交錯時，較晚 commit 的值可能被較早的值覆蓋，除非用版本號做條件寫入。
- TTL 的角色？→ 最後一道保險；任何失效機制失效時，資料最多舊 TTL 這麼久。
- 可以接受最終一致嗎？→ 案件查詢多半可以；給付金額、餘額不行，應直接讀 DB 或用更強的機制。

**地雷**

- 先刪快取再更新 DB，還說不會有舊值。
- 把「刪快取失敗」當成寫入失敗而 rollback 業務交易。

---

### Q2. 什麼時候刪？交易內還是 commit 後？

**60 秒版**

- **commit 後刪**（本專案）：用 `@TransactionalEventListener(phase = AFTER_COMMIT)`。
- 交易內刪的競態：刪除後、commit 前，另一個讀請求 miss → 讀 DB 看到舊值（新值還沒 commit）→ 把舊值寫回快取；commit 後快取就是舊的。
- rollback 時：`AFTER_COMMIT` 不會觸發，所以不會白刪；快取與 DB 都維持原值。
- listener 在 commit 後同步執行（同一執行緒），所以回應送出前已完成刪除。
- 刪除失敗已無法回滾交易；catch `DataAccessException`、記 warn，靠 TTL。

**追問**

- 用 `@EventListener` 會怎樣？→ 交易還沒 commit 就刪，會出現上面的競態；rollback 時也會白刪。
- 用 `TransactionSynchronization` 可以嗎？→ 可以，`AFTER_COMMIT` 本質就是它；事件寫法比較乾淨、可測試。
- listener 裡再開交易可以嗎？→ 可以但不必要；刪 Redis 不需要 DB 交易。
- 沒有交易時發布事件？→ 預設不執行；需要時加 `fallbackExecution = true`。

**地雷**

- 在 `@Transactional` 方法裡直接 `redis.delete()` 就宣稱一致。
- 把 `AFTER_COMMIT` 的例外往外丟，讓呼叫端以為業務失敗（其實已 commit）。

---

### Q3. 為什麼用事件，而不是直接在 `ClaimService` 呼叫快取？

**60 秒版**

- `ClaimCacheService` 已經依賴 `ClaimService`（miss 回源）；若 `ClaimService` 再依賴 `ClaimCacheService`，就是循環依賴。
- 事件讓方向變成單向：domain 只說「案件變了」，快取層自己決定怎麼處理。
- 事件只帶 `claimId`：不把 entity 或 DTO 放進事件，避免 listener 拿到過期資料、也避免洩漏領域物件。
- `ClaimService` 的三個寫入點：`changeStatus`、`assign` 發布事件；`create` 不用（新 id 沒有快取）。

**追問**

- 事件遺失怎麼辦？→ 同步的 Spring event 不會「遺失」，但 listener 失敗不影響交易；需要可靠性就改 outbox／訊息佇列。
- 事件可以非同步嗎？→ `@Async` + `AFTER_COMMIT` 可降低延遲，但要注意執行順序與執行緒池滿。
- 多個 listener 可以嗎？→ 可以，例如快取失效 + 搜尋索引更新，彼此獨立。

**地雷**

- 為了省事讓 service 互相注入，形成循環依賴。
- 事件裡放整個 entity，listener 在交易外讀 lazy 關聯爆炸。

---

### Q4. 刪快取就保證一致嗎？殘留的競態窗口

**60 秒版**

- 仍有窗口：讀請求 R 在寫入 W commit 前讀到舊值 → W commit 並刪快取 → R 才把舊值寫回快取。
- 結果：快取舊到 TTL 為止（最長 5 分鐘）。
- 緩解：
  1. 延遲雙刪：commit 後刪一次，延遲約 300–500 ms 再刪一次。
  2. 值帶版本號：寫回快取前比對版本（`SET` 條件式），舊版本不能覆蓋。
  3. 縮短 TTL（代價是 miss 變多）。
  4. 讀取時 single-flight，避免大量併發補同一把 key。
- 本專案目前只做「commit 後刪一次」，殘留窗口靠 TTL 收斂；延遲雙刪列為後續。

**追問**

- 延遲雙刪的延遲怎麼選？→ 依「最慢的讀請求 + 寫請求」估計；太短沒用、太長增加刪除次數。
- 雙刪能完全解決嗎？→ 不能保證 100%，只是把窗口縮小；要更強就得版本號或直接讀 DB。
- 為什麼不鎖住讀取？→ 會把快取變成瓶頸，失去加速意義。

**地雷**

- 說「刪快取後一定一致」。
- 只用 TTL 卻設很長（例如 24 小時）。

---

### Q5. 刪除失敗、Redis 掛掉怎麼辦？

**60 秒版**

- 刪除失敗：交易已 commit，回應仍應成功；記 warn／metric，靠 TTL 保底。
- Redis 整台掛掉：讀取降級 DB（D11 已做）；寫入照常，因為失效只是 `DEL`。
- 想要更強：把「待刪 key」寫進 outbox，背景重試；或用 binlog（Canal／Debezium）訂閱變更後刪快取。
- 取捨：快取是加速器，不該成為寫入可用性的單點。

**追問**

- 為什麼不用 Redis 交易／Lua 保證刪除？→ 刪除是單一 `DEL`，不需要；重點是時機與失敗處理。
- 重試會不會刪錯？→ key 只帶 id，重試冪等。
- 監控什麼？→ eviction 失敗次數、cache hit ratio、DB QPS 變化。

**地雷**

- Redis 掛掉就讓寫入 API 500。
- 刪除失敗完全沒有 log／metric，線上無法發現。

---

### Q6. 多實例與 local cache 有什麼不同？

**60 秒版**

- 本專案快取在 Redis：多實例共用同一份，任一個實例刪 key，全部實例都看得到。
- 若加 local cache（Caffeine）：每個實例各有一份，刪 Redis 不會清掉別人的 local cache。
- local cache 失效：pub/sub 廣播、版本號、或很短的 TTL；通常用「Redis 為 L2、local 為 L1 + 短 TTL」。
- 多實例下有狀態的東西（local cache、in-memory session）都要額外設計，不能只靠單機同步。

**追問**

- 兩層快取好處？→ L1 擋熱 key、降低 Redis 網路往返；代價是一致性更難。
- 什麼資料適合 L1？→ 變動少、可容忍秒級舊值（設定檔、代碼表）。
- 為什麼本專案不加？→ 現階段單實例，先把 Redis 一致性講清楚。

**地雷**

- 多實例只清自己 JVM 的 local cache。
- 以為 Redis 快取等於 local cache 也一致。

---

## D12 實測

| 項目 | 結果 |
|---|---|
| 測試總數 | 51 支全綠（+5） |
| 狀態變更 | PATCH 成功 → key 被刪 → 下次 GET 回新狀態並重新快取 |
| 派案 | POST assign → key 被刪 → 下次 GET 看到 `assignee` |
| 失敗轉移 | 409 → 交易 rollback → 快取保留原值 `SUBMITTED` |
| 明確 rollback | `TransactionTemplate` 丟例外 → listener 不觸發、key 仍在 |
| 機制 | `ClaimChangedEvent` + `@TransactionalEventListener(AFTER_COMMIT)` |
| 殘留風險 | 讀寫競態窗口仍在，靠 TTL 5 分鐘收斂；延遲雙刪未做 |
