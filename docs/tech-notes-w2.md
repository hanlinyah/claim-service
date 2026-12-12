# Week 2 技術重點（claim-service）

> 用法：每題先不看筆記、用自己的話講 60–90 秒，再對照「關鍵字」。講不出來的做記號，隔天再講一次。
> 本檔隨 W2 進度累積：D9 派案競態與鎖、D10 稽核與隔離級別、D11 Redis 快取、D13 慢 SQL。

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
