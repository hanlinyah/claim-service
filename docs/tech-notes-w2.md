# Week 2 技術重點（claim-service）

> 用法：每題先不看筆記、用自己的話講 60–90 秒，再對照「關鍵字」。講不出來的做記號，隔天再講一次。
> 本檔隨 W2 進度累積：D9 派案競態與鎖、D11 Redis 快取、D13 慢 SQL。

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

## 本日實測

| 項目 | 結果 |
|---|---|
| 測試總數 | 35 支全綠 |
| 併發測試 | 10 threads → 1 成功、9 個 `ObjectOptimisticLockingFailureException` |
| 最終狀態 | `assignee` 為唯一成功者、`version = 1` |
| 派案 API | `POST /api/v1/claims/{id}/assign`，重複派案 409 `CLAIM_ALREADY_ASSIGNED` |
| 狀態機 | 派案不改變狀態；仍由 `PATCH /api/v1/claims/{id}/status` 管理 |
