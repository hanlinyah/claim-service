# 技術問答筆記（claim-service）

> 以問答整理本專案的設計取捨、原理與實測數據，適合通勤或零碎時間閱讀。
> 每題先自己想一遍，再對照「重點」、「延伸討論」與「常見誤解」。
> 對應版本：`v0.3.0`（W3 完成：D15 給付冪等、D16 容器化、D17 Compose 全棧、D18 GitHub Actions CI、D19 可觀測性與 JVM 排查；Java 21、Spring Boot 4.2、MySQL 8.4、Redis 7.4）；最後更新 2026-12-23。

---

## 一、Java 與 Spring 基礎


### Q1. Java 8 到 21，你實際用過哪些新特性？

**重點**

- `record`：不可變資料載體，自動產生 `equals/hashCode/toString`；本專案用它做 `ApiResponse`、`CreateClaimRequest`、`ClaimResponse`、`PageResponse`
- `var`：**只能用在區域變數**，編譯期推斷型別，不影響執行期
- `sealed interface` + `permits`：限制實作類型，適合「有限的狀態／結果種類」
- pattern matching（`instanceof` 與 `switch`）：少寫轉型與 `if` 鏈
- text block `"""`：JSON、SQL 多行字串；測試裡的 request body 就是這樣寫的
- `Optional`、`Stream`：Java 8 就有，重點是不要拿 `Optional` 當欄位型別
- virtual threads（Java 21 正式）：用**阻塞式寫法**就能有高吞吐；**不要池化**，也不要用在 CPU-bound

**延伸討論**

- record 可以繼承嗎？→ 不行，隱含 `final`，但可以實作 interface
- record 適合當 JPA entity 嗎？→ 不適合：需要 no-arg constructor、可變狀態、代理
- virtual thread 會不會讓 synchronized 出事？→ 會 pin 住 carrier thread（Java 21 的已知限制），IO 阻塞建議用 `ReentrantLock`

**常見誤解**

- 說「virtual thread 一定比平台執行緒快」
- 說「var 是動態型別」（它是靜態強型別，只是省略宣告）

---

### Q2. HashMap 的實作原理？為什麼容量是 2 的次方？

**重點**

- 結構：`Node[] table` + 鏈結串列；單一 bucket 超過 **8** 個且容量 ≥ **64** 時轉紅黑樹
- 定位：`hash = h ^ (h >>> 16)`（高位參與運算）、`index = (n - 1) & hash`
- 容量 2 的次方：讓 `(n-1) & hash` 等價於取餘數，且位元運算快
- 負載因子 0.75：空間與碰撞的折衷；超過就 `resize` 成兩倍，重新分配
- Java 8 之後尾插法（避免舊版頭插法在併發下成環）

**延伸討論**

- `equals` 回 true 時 `hashCode` 一定要相同嗎？→ 是，合約；反之不要求
- 為什麼用可變物件當 key 很危險？→ `hashCode` 變了，就找不到原本的 bucket
- HashMap 執行緒安全嗎？→ 不安全；併發用 `ConcurrentHashMap`（分段 CAS + synchronized 單 bucket）

**常見誤解**

- 說「HashMap 執行緒安全」
- 說「鏈結長度到 8 就一定轉紅黑樹」（還要容量 ≥ 64，否則先 resize）

---

### Q3. IoC / DI 與 Bean 生命週期？

**重點**

- IoC：物件建立與相依關係交給容器；DI 是實現手段
- 三種注入：建構子（推薦）、setter、欄位（不推薦，難測試、可能 null）
- 生命週期：`BeanDefinition` 載入 → 實例化 → 屬性填充 → `Aware` 回呼 → `BeanPostProcessor#before` → `@PostConstruct`／`afterPropertiesSet`／`init-method` → `BeanPostProcessor#after`（**AOP 代理在這一步產生**）→ 使用 → `@PreDestroy`
- 本專案全部用建構子注入，所以 `ClaimServiceTest` 可以不啟動 Spring 直接 `new`

**延伸討論**

- 循環依賴怎麼解？→ 三級快取（singletonObjects / earlySingletonObjects / singletonFactories），**只對 setter／欄位注入有效**；建構子注入無法解，會直接報錯
- `@PostConstruct` 裡可以呼叫其他 bean 嗎？→ 可以，但交易代理可能還沒完全套用；需要交易請用 `ApplicationRunner` 或事件
- prototype bean 誰負責銷毀？→ 容器不管，呼叫端自己處理

**常見誤解**

- 說「建構子注入也能解循環依賴」
- 說「BeanPostProcessor 在初始化之後才執行」（before 在初始化前）

---

### Q4. Spring Boot 自動配置怎麼運作？

**重點**

- `@SpringBootApplication` = `@SpringBootConfiguration` + `@EnableAutoConfiguration` + `@ComponentScan`
- `@EnableAutoConfiguration` 會載入 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 列出的配置類
- 每個自動配置都掛條件：`@ConditionalOnClass`、`@ConditionalOnMissingBean`、`@ConditionalOnProperty`
- 「使用者自訂優先」：你定義了 `DataSource`，自動配置就退讓
- `starter` 只是「一組相依 + 對應的自動配置」

**延伸討論**

- 怎麼看哪些自動配置生效？→ `--debug` 或 `/actuator/conditions`
- 怎麼排除某個自動配置？→ `@SpringBootApplication(exclude = ...)` 或 `spring.autoconfigure.exclude`
- 為什麼 `application.yml` 能覆蓋預設？→ 外部化配置的優先順序（命令列 > 環境變數 > profile yml > application.yml > 預設值）

**常見誤解**

- 說「自動配置是掃描 classpath 後自動 new 物件」（少了條件判斷與退讓機制）

---

### Q5. REST API 你會怎麼設計？

**重點**

- 資源導向：`/api/v1/claims`、`/api/v1/claims/{id}`；動詞交給 HTTP method
- `POST` 建立 → **201 + `Location` header**；`GET` 查詢 → 200；`DELETE` → 204
- `PUT` 全量取代、`PATCH` 部分更新；`PUT` / `DELETE` 應具 **idempotency**
- 錯誤也要有結構：本專案統一 `{code, message, data}`，並用 `code` 表達業務語意
- 版本化：路徑 `/v1`，最簡單也最常見

**延伸討論**

- `POST` 重複送會建兩筆怎麼辦？→ idempotency key（後續的給付冪等就是這個主題）
- 為什麼不把 entity 直接回傳？→ 洩漏內部欄位、lazy 序列化、schema 變更等於 API 破壞性變更
- 400 和 409 怎麼分？→ 400 是格式／驗證錯誤；409 是狀態衝突（重複、版本不合）

**常見誤解**

- `POST` 回 200
- 用 GET 做「改變狀態」的操作

---

### Q6. Validation 與全域例外處理怎麼做？

**重點**

- 在**邊界**驗證：`@Valid @RequestBody`，DTO 上用 `@NotBlank`、`@NotNull`、`@DecimalMin`、`@Digits`
- 失敗丟 `MethodArgumentNotValidException` → `@RestControllerAdvice` 統一轉 400
- 業務例外（`ClaimNotFoundException`）→ 404；資料衝突 → 409
- **4xx 是請求方的錯，5xx 是伺服器的錯**：JSON 格式錯誤也曾被我錯放到 500，已修正為 `INVALID_REQUEST` 400
- 保底 `Exception` handler 只回通用訊息，**完整 stack trace 只進 log**（避免洩漏內部結構與個資）

**延伸討論**

- `@ControllerAdvice` 怎麼挑 handler？→ 最具體的例外型別優先
- 驗證訊息怎麼在地化？→ `messages.properties` + `MessageSource`
- 為什麼要 `@Digits(fraction = 2)`？→ 金額只接受兩位小數，錯在入口就擋掉

**常見誤解**

- 把格式錯誤回 500（會讓監控誤報、前端誤以為可重試）
- 把 exception message 原樣回給前端

---

### Q7. `@Transactional` 的行為與陷阱？

**重點**

- 原理：Spring AOP 代理在方法前後開／提交交易；**自我呼叫（`this.xxx()`）不經過代理 → 失效**
- 傳播：`REQUIRED`（預設，加入或新開）、`REQUIRES_NEW`（新連線、外層 suspend；本專案的稽核**沒有**用它，見第三節）
- rollback：預設只對 `RuntimeException` / `Error`；checked exception 要 `rollbackFor`
- `readOnly = true`：關閉 dirty checking、可走唯讀連線
- 交易內**不要**呼叫外部 API／寄信，會拉長連線與鎖的持有時間
- `private`、`final` 方法加 `@Transactional` 無效

**延伸討論**

- 交易 rollback 後 catch 例外繼續用會怎樣？→ 交易已 mark rollback-only，commit 時拋 `UnexpectedRollbackException`
- 交易邊界該畫在哪？→ Service 的 public 業務方法；Controller 不開
- 為什麼 `open-in-view=false` 要搭配 DTO？→ 交易結束 entity 就 detached，lazy 關聯在序列化時會爆

**常見誤解**

- 說「加在 private 方法上也有效」
- 說「checked exception 也會自動 rollback」

---

### Q8. 單元測試、切片測試、整合測試怎麼分工？

**重點**

- **unit**：只測一個類別，協作者 mock；毫秒級。本專案 `ClaimServiceTest` 用建構子注入 + Mockito，不啟動 Spring
- **slice**：只載入一層，如 `@WebMvcTest`（MVC）、`@DataJpaTest`（JPA）
- **integration**：`@SpringBootTest` + 真外部服務；本專案用 **Testcontainers 起真 MySQL**，Flyway 每次重建 schema
- 為什麼不用 H2？→ 方言、collation、鎖、隔離級別都不同，會出現「H2 綠、MySQL 紅」
- 測試隔離：`@Transactional` 讓每個測試 rollback（**`RANDOM_PORT` 無效**，因為不同執行緒／連線）

**延伸討論**

- `ddl-auto=validate` 驗什麼？→ 表／欄位存在與 JDBC 型別；**不驗 precision、unique、index**
- 所以約束怎麼測？→ 另外寫 repository 測試，例如重複 `claim_no` 必須拋 `DataIntegrityViolationException`
- `saveAndFlush` 後 `findById` 為什麼拿到舊值？→ 一級快取命中；要看 DB 真值需 `entityManager.clear()`

**常見誤解**

- 說「H2 跟 MySQL 行為一樣」
- 說「有 integration test 就不用 unit test」（回饋太慢）

---

### Q9. 索引怎麼設計？什麼情況用不到？

**重點**

- InnoDB 用 **B+ tree**：非葉節點只存 key、葉節點以鏈結串列相連 → 樹矮、範圍掃描快
- 主鍵是**聚簇索引**（資料在葉節點）；二級索引葉節點存主鍵 → 查非索引欄位要**回表**
- **覆蓋索引**：查詢欄位全在索引內 → `Using index`，不回表
- **最左前綴**：`(status, created_at)` 沒有 `status` 條件時，`created_at` 無法單獨用來過濾／排序
- 用不到索引：`LIKE '%abc'`、欄位加函式（`WHERE DATE(created_at)=...`）、型別不一致、選擇性太低
- `Using filesort` 代表無法用索引順序滿足 `ORDER BY`

**延伸討論**

- 索引越多越好嗎？→ 不是：每個 INSERT 要維護 B+ tree、佔磁碟與 buffer pool、優化器更難選
- 怎麼確認索引有效？→ `EXPLAIN`（`type`、`key`、`key_len`、`Extra`）+ `EXPLAIN ANALYZE` 看實際耗時；本專案 129ms → 3.49ms
- ASC 索引能服務 `ORDER BY ... DESC` 嗎？→ 可以，`Backward index scan`；混合方向才需要降序索引

**常見誤解**

- 說「索引一定讓查詢變快」（小表、低選擇性、回表成本都可能讓它變慢）
- 說「`type=index` 就是全表掃描」

---

### Q10. 分頁怎麼做？深分頁有什麼問題？

**重點**

- `LIMIT offset, size`：MySQL 仍要**掃過並丟棄**前 `offset` 列，成本隨頁碼線性上升
- 深分頁解法：**keyset pagination**（`WHERE (created_at, id) < (?, ?)`），效能穩定、但不能跳頁
- `COUNT(*)` 也是成本：Spring Data 的 `Page` 會多發一條 count；可用 `Slice`（只回 `hasNext`）、快取總數、或改「載入更多」
- 排序一定要有 **tie-breaker**（例如 `id`），否則同時間的資料在翻頁時可能重複或遺漏
- 本專案：`page` 0-based、`size` 上限 100、排序 `createdAt DESC, id DESC`

**延伸討論**

- 為什麼不直接把 `Page` 序列化回前端？→ `PageImpl` 的 JSON 結構不穩定，且暴露 `pageable`、`sort` 等內部欄位
- offset 分頁 vs keyset 分頁怎麼選？→ 後台表格需要跳頁 → offset；無限滾動／時間軸 → keyset
- 為什麼 `size` 要設上限？→ 防止 `size=1000000` 造成 DB 與記憶體壓力

**常見誤解**

- 說「`LIMIT 100000, 20` 只掃 20 列」
- 分頁排序只用 `created_at`（沒有唯一鍵 tie-breaker）

---

## 二、狀態機、樂觀鎖與派案併發

### Q11. 狀態機怎麼設計？非法轉移為什麼回 409？

**重點**

- 用 `EnumMap<ClaimStatus, Set<ClaimStatus>>` 宣告合法轉移表；`ClaimStatus.canTransitionTo()` 判斷，`Claim.transitionTo()` 只在合法時改狀態。
- 合法流轉：`SUBMITTED → UNDER_REVIEW → APPROVED／REJECTED → PAID`；API 是 `PATCH /api/v1/claims/{id}/status`。
- 非法轉移丟 domain 例外，由 `GlobalExceptionHandler` 轉 `409 INVALID_STATUS_TRANSITION`。
- 用轉換表而不是 `if/else`：規則集中一處、可窮舉測試、新增狀態只改一處。
- 409 而非 400：請求格式正確，是與目前資源狀態衝突（例：`PAID` 不能再回 `SUBMITTED`）。
- 狀態機是 domain 規則，不能只靠前端或 DB constraint 擋。

**延伸討論**

- 非法狀態轉移與樂觀鎖衝突都回 409，但 `code` 不同：`INVALID_STATUS_TRANSITION`、`CONCURRENT_UPDATE`。
- 若未來狀態變多、需要不同角色才能轉移，可把「角色 × 狀態」放進轉換表，而不是散在 service。

**常見誤解**

- 把非法狀態轉移回 400（請求本身合法，錯在目前狀態）。
- 只在 Controller 檢查狀態，service 沒有 guard。

---

### Q12. 為什麼派案不直接改狀態？

**重點**

- 派案（assign）只設定 `assignee`；案件狀態仍由 `ClaimStatus` 狀態機管理。
- 規則：只有 `SUBMITTED` 且 `assignee` 為 `null` 的案件可以派案；派案後 `assignee` 不可覆寫。
- 若派案順便把狀態改成 `UNDER_REVIEW`，`PATCH /status` 也能走同一條路，兩條路徑重疊，權限、稽核、測試都要維護兩份。
- 本專案：派案後 `status` 仍是 `SUBMITTED`，回應的 `version` 從 0 變 1，代表確實寫入 DB。
- 現實語意：主管先派案，理賠員之後才開始審核；「派給誰」和「進行到哪」是兩個維度。

**延伸討論**

- 已派案可以換人嗎？→ 目前回 409；換人應是獨立的 reassign 用例，需記錄原指派人員與原因。
- 派案後可以取消嗎？→ 需要 unassign 用例，且要定義哪些狀態允許取消。
- 誰能派案？→ 目前沒有權限模型；正式系統要角色（例如主管）＋稽核紀錄。
- `assignee` 為什麼不用關聯表？→ 目前是單一指派、無人員主檔；若需要「一人多案、案件歷程」再正規化。

**常見誤解**

- 把「派案」和「開始審核」當成同一件事。
- 用 `status` 欄位兼任「有沒有指派」，造成狀態爆炸。

---

### Q13. `@Version` 樂觀鎖怎麼運作？什麼時候進版？

**重點**

- Entity 欄位加 `@Version Long version`；Hibernate 在 **flush** 時產生：

```sql
UPDATE claim
SET assignee = ?, version = version + 1
WHERE id = ? AND version = ?
```

- 影響 1 列 → 成功；影響 0 列 → 版本已被別人改掉，Hibernate 丟 `OptimisticLockException`，Spring 轉成 `ObjectOptimisticLockingFailureException`，本專案回 409 `CONCURRENT_UPDATE`。
- **遞增發生在 flush，不是呼叫 setter 時**。所以 service 要 `flush()` 之後再組 DTO，回應的 `version`、`updatedAt` 才是 DB 的結果。
- 本專案 `assign` 與 `changeStatus` 都走「`findById` → 改狀態 → `flush()` → map DTO」。

**延伸討論**

- 為什麼不用 `synchronized`？→ 只保護單一 JVM；多節點、多執行個體無效，且會讓交易變長。
- 兩個交易改不同欄位會衝突嗎？→ 會，版本是整列的；這是樂觀鎖的粗粒度代價。
- 悲觀鎖差在哪？→ `SELECT ... FOR UPDATE` 先拿資料列鎖，第二個請求會**等**，不是失敗。
- 重試要放哪一層？→ 由呼叫端（API client 或上層服務）重讀最新版本後重試；重試要有次數上限與 backoff。

**常見誤解**

- 以為呼叫 `save()` 或改完欄位就會進版（要 flush／commit）。
- 把 `@Version` 說成「分散式鎖」——它只保護同一個資料庫的同一列。

---

### Q14. 悲觀鎖、樂觀鎖、Redis 分散式鎖怎麼選？

**重點**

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

**延伸討論**

- 為什麼解鎖要 token？→ 避免 A 的鎖過期後被 B 拿到，A 卻把 B 的鎖刪掉。
- 為什麼解鎖要用 Lua？→ 「比對＋刪除」必須原子，否則比對完、刪除前可能被別人取走。
- TTL 太短／太長？→ 太短：工作沒做完鎖就過期；太長：持有者崩潰後其他人等太久。
- Redlock 一定安全嗎？→ 多節點可降低單點失效，但仍依賴時鐘與網路假設，學術與工程界仍有爭議；能用 DB 約束解決就不要靠它。

**常見誤解**

- 用 Redis 鎖保護「單一 DB 交易」——多繞一圈，還沒有 DB 交易的一致性。
- 忘記 TTL，或解鎖不比對 token。
- 說「樂觀鎖一定比悲觀鎖快」——要看衝突率與重試成本。

---

### Q15. 10 個執行緒的併發測試怎麼寫才穩定？

**重點**

- 目標：10 個執行緒同時派案同一張案件，**只有 1 個成功、9 個版本衝突**。
- 三個坑：
  1. **測試方法不能加 `@Transactional`**：seed 資料未 commit，其他執行緒的交易看不到，會變成 `NoSuchElementException`。
  2. **只讓執行緒「同時起跑」不夠**：`CountDownLatch` 只同步開始，不保證「都讀完才寫」；晚讀到的執行緒會看到已進版，導致 2 個以上成功。
  3. **連線池**：每個交易在 barrier 等待時都握著一條連線；10 個執行緒需要至少 10 條（Spring Boot 預設 Hikari 上限就是 10）。
- 正確做法：每個執行緒用 `TransactionTemplate` 開交易，`findById` 之後才 `CyclicBarrier.await()`，確保全數讀到 `version=0`，再 `assignTo`＋`flush()`。
- MySQL 角度：`SELECT` 在 REPEATABLE READ 下建立快照；`UPDATE ... WHERE version = 0` 是 current read，會看最新已 commit 的資料，所以只有第一個成功。
- 例外要分類：只把 `ObjectOptimisticLockingFailureException` 算衝突，其他例外單獨收集，避免把逾時或 SQL 錯誤誤判成衝突。

**延伸討論**

- 為什麼不直接呼叫 `claimService.assign`？→ service 內部的 `findById` 與 `flush` 之間沒有 hook 可以放 barrier；service 路徑另由 API 測試覆蓋，這裡驗證的是同一組 JPA 操作。
- 為什麼不使用 `@DirtiesContext`？→ 容器與 context 共用較快；測試資料用隨機 `claimNo` 避免衝突。
- 可以測悲觀鎖版本嗎？→ 可以，把 barrier 放在 `SELECT ... FOR UPDATE` 之後，結果會是「1 成功、9 個讀到已派案後回 409」，而不是版本例外。

**常見誤解**

- 只用 start latch 就宣稱「已驗證併發」。
- 在測試方法加 `@Transactional`，或把任何例外都算成衝突。
- 把連線池調小卻沒同步調整執行緒數，測試卡死。

---

### Q16. 樂觀鎖防不了什麼？

**重點**

- 樂觀鎖只防「**同時**寫入同一列」的 lost update。
- 防不了 **stale decision**：使用者早上看到 `SUBMITTED`，下午才按核准；伺服器每次都讀最新狀態，若已變成 `UNDER_REVIEW`，照樣核准成功。要做到「根據我看到的版本才能改」，API 要收 `If-Match` 或 body 帶 `expectedVersion`，service 比對後才放行。
- 防不了 **重試風暴**：衝突時若無上限地自動重試，會把 DB 打更慘；要 backoff＋jitter＋次數上限。
- 防不了 **非冪等副作用**：例如給付金流，重試可能重複付款；需要冪等鍵（後續的給付冪等）。
- 防不了 **跨服務一致性**：需要 outbox／saga 等模式，不是單一 DB 的版本欄位能處理。

**延伸討論**

- 409 對 client 的意義？→ 「你的請求沒有套用，請重讀最新資源再決定」；不是 500，也不該無限重試。
- 什麼時候適合用條件式 UPDATE？→ 高衝突、命令式操作、可接受回傳受影響列數；例如 `UPDATE ... WHERE assignee IS NULL`。缺點是繞過 entity 的 `@PreUpdate` 與 domain guard，`updated_at` 要自己設。

條件式 UPDATE 範例：

```sql
UPDATE claim
SET assignee = ?, version = version + 1, updated_at = ?
WHERE id = ? AND assignee IS NULL AND status = 'SUBMITTED'
```

受影響 1 列 → 成功；0 列 → 已被派案或狀態不符，回 409。少一次 `SELECT`、不靠例外控制流程，但生命週期回呼與業務規則要自己補。

**常見誤解**

- 把 409 當成 500，或無限量自動重試。
- 以為有 `@Version` 就不需要冪等鍵。
- 用樂觀鎖處理「跨服務」的資源競爭。

---

### 實測數據

| 項目 | 結果 |
|---|---|
| 測試總數 | 35 支全綠 |
| 併發測試 | 10 threads → 1 成功、9 個 `ObjectOptimisticLockingFailureException` |
| 最終狀態 | `assignee` 為唯一成功者、`version = 1` |
| 派案 API | `POST /api/v1/claims/{id}/assign`，重複派案 409 `CLAIM_ALREADY_ASSIGNED` |
| 狀態機 | 派案不改變狀態；仍由 `PATCH /api/v1/claims/{id}/status` 管理 |

---

## 三、稽核、交易邊界與隔離級別

### Q17. 為什麼稽核要和業務寫在同一個交易？

**重點**

- 業務更新與稽核 insert 都在同一個 `@Transactional`：commit 一起成功、rollback 一起消失。
- 不會出現「狀態改了但沒紀錄」或「狀態沒改、稽核卻說改了」。
- 用 `REQUIRES_NEW` 會**掛起外層交易**、讓稽核獨立 commit；後續步驟失敗時，反而留下與事實不符的紀錄。
- 例外：若合規要求「失敗也要留紀錄」，應另建失敗事件／outbox，而不是把成功路徑的稽核切成獨立交易。
- 本專案：`changeStatus`／`assign` 先改 entity、`flush()`，再 `claimAuditRepository.save(...)`，全部在同一個交易。

**延伸討論**

- `REQUIRED` 與 `REQUIRES_NEW` 差在哪？→ `REQUIRED` 加入現有交易；`REQUIRES_NEW` 掛起外層、開新交易、獨立 commit。
- 同交易內寫入順序重要嗎？→ 原子性由交易保證；順序影響鎖與可見性，但不影響 all-or-nothing。
- 稽核表要不要 FK？→ 不一定要。稽核要長期保留，FK 會讓案件刪除受限；用 `claim_id` + index，參照完整性由應用維護。
- `actor` 從哪來？→ 目前是 `X-Actor` header（預設 `system`），正式系統接 `SecurityContext` 的 principal。

**常見誤解**

- 把稽核寫在交易外（或 `REQUIRES_NEW`）還說有原子性。
- 稽核表允許 UPDATE／DELETE；稽核應該是 append-only。

---

### Q18. 怎麼測交易 rollback？

**重點**

- 測試方法**不加** `@Transactional`：測試自己的交易還沒結束，無法觀察「rollback 後的狀態」。
- 用 `TransactionTemplate` 開交易 → 呼叫 service（`REQUIRED` 加入）→ 故意丟例外 → template 回滾。
- 斷言三件事：`claim.status` 回到原值、`version` 沒進版、`claim_audit` 0 筆。
- 這支測試會抓到：service 把稽核改成 `REQUIRES_NEW`、或把稽核寫到交易外。
- 反向再測 commit：`status` 已變、`version = 1`、稽核 1 筆。

**延伸討論**

- 為什麼不用 mock 讓 audit save 丟例外？→ 可以，但 `TransactionTemplate` + 真 DB 更接近 production，也不用替換 bean（避免 context 分裂）。
- 例外類型要斷言嗎？→ 至少斷言例外往外丟、後續讀到舊值；比對訊息容易耦合。
- 為什麼 `flush()` 在稽核之前？→ 讓 `version`／`updatedAt` 先回填，回應才是 DB 的結果；原子性不受影響。

**常見誤解**

- 在 `@Transactional` 測試裡斷言「rollback 後沒資料」。
- 只驗證 claim 回滾，沒驗證 audit（或反之）。

---

### Q19. 隔離級別與 MVCC

**重點**

| 級別 | Dirty read | Non-repeatable read | Phantom | InnoDB 行為 |
|---|---|---|---|---|
| `READ UNCOMMITTED` | 可能 | 可能 | 可能 | 非鎖定讀，可能讀到未 commit |
| `READ COMMITTED` | 不會 | 可能 | 可能 | 每條 SELECT 建新 snapshot |
| `REPEATABLE READ`（預設） | 不會 | 不會 | 一般 SELECT 不會 | 第一次 SELECT 建 snapshot；加鎖讀是 current read |
| `SERIALIZABLE` | 不會 | 不會 | 不會 | 一般 SELECT 隱式加 shared lock |

- MVCC：undo log + read view；RR 的交易看到的是「第一次讀取時的快照」。
- **current read**：`SELECT ... FOR UPDATE`、`UPDATE`、`DELETE` 讀最新已 commit 資料，搭配 next-key lock 防範圍插入。
- 本機實測：RC 第二次 SELECT 由 10 → 20；RR 第二次仍 10，commit 後才 20；RR 的 `COUNT(*)` 仍 1，但 `FOR UPDATE` 看到 2 列。

**延伸討論**

- 為什麼 RR 的一般 SELECT 沒有 phantom？→ 快照讀、不加鎖；不是靠 next-key lock。
- Phantom 什麼時候會出現？→ 加鎖讀／更新時，或 RC 下的重複查詢。
- Gap lock 是什麼？→ next-key lock = record lock + gap lock，阻止其他交易在範圍內插入。
- 隔離級別越高越好嗎？→ 不；鎖與 undo 成本、deadlock 機率都上升。

**常見誤解**

- 說「RR 完全沒有 phantom」——只對一致讀成立。
- 把 MVCC 說成「每個交易複製一份資料」。

---

### Q20. Lost update 怎麼發生、怎麼解？

**重點**

- 兩個交易都讀到 10，各自計算 11，先後寫回 11；兩邊都成功，但只加了一次。
- 解法：
  1. 原子 SQL：`UPDATE ... SET v = v + 1`（DB 用 current read）
  2. `SELECT ... FOR UPDATE`（悲觀鎖）
  3. `@Version`（樂觀鎖，衝突回 409）
- 選型看衝突率與重試成本；跨服務才考慮 Redis 鎖。

**延伸討論**

- 為什麼 `v = v + 1` 不會 lost update？→ 讀與寫在同一條 SQL，由 DB 在 current read 上計算。
- 樂觀鎖與悲觀鎖怎麼選？→ 衝突低選樂觀（不 block）；衝突高、交易短選悲觀。
- 隔離級別能解決嗎？→ 不能取代應用層的 read-modify-write 保護；RR 只保證快照一致。

**常見誤解**

- 用「先 SELECT 再 UPDATE」處理計數／餘額，卻沒有鎖或版本。
- 以為提高隔離級別就自動解決 lost update。

---

### 實測數據

| 實驗 | 設定 | 觀察 |
|---|---|---|
| Dirty read | `READ UNCOMMITTED` | A 看到 B 未 commit 的 99；B rollback 後回到 10 |
| Non-repeatable read | `READ COMMITTED` | 同交易第二次 SELECT 由 10 → 20 |
| 快照 | `REPEATABLE READ` | 第二次仍 10；commit 後才 20 |
| Phantom | `REPEATABLE READ` | 一般 `COUNT(*)` 仍 1；`FOR UPDATE` 看到 2 列 |
| Lost update | `READ COMMITTED` | 兩個交易都寫 11，最終 11（少加一次） |
| 測試 | 全專案 | 42 支全綠；rollback 後 claim 與 audit 皆為 0 筆 |

---

## 四、Redis cache-aside 與快取三兄弟

### Q21. cache-aside 的讀取路徑怎麼設計？

**重點**

- 讀：Redis `GET claim:v1:{id}` → hit 直接回；miss 查 DB → 寫回 Redis（設 TTL）→ 回。
- key 帶 `v1`：DTO 結構一改就升版，避免舊 JSON 反序列化失敗。
- 值存 `ClaimResponse` 的 JSON 字串（`StringRedisTemplate`）。
- TTL = 5 分鐘 + 0–60 秒隨機 jitter；避免大量 key 同時過期。
- Redis 故障：catch `DataAccessException` → 記 `redis_error` → 直接查 DB。快取是加速器，不是 source of truth。
- 封裝在 `ClaimCacheService`：Controller 的 GET 走它，`ClaimService` 完全不知道快取存在。
- 指標：`claim.cache.requests{result=hit|miss|null_hit|redis_error}`。

**延伸討論**

- 為什麼不把快取寫進 `ClaimService.getById`？→ 讀取加速與 domain 邏輯分開；`ClaimService` 也被寫入路徑呼叫，混進去會讓快取語意不清楚。
- 為什麼用 cache-aside 而不是 write-through？→ 按需載入、實作簡單、快取層故障不影響寫入；代價是第一次一定 miss。
- 為什麼不用 `@Cacheable`？→ 可以，但 null 快取、TTL jitter、降級、metric 都要自訂；先手寫看清楚每個分支。
- Jackson 3：Boot 4 用 `tools.jackson.*`，`ObjectMapper`／`JsonMapper` 都在 `tools.jackson.databind`；`JsonProcessingException` 已改成 unchecked 的 `JacksonException`。

**常見誤解**

- 把快取當資料來源，Redis 掛掉就整個 API 500。
- key 沒有版本或 namespace，改 DTO 後舊資料反序列化失敗。

---

### Q22. 快取穿透（penetration）怎麼防？

**重點**

- 穿透：查「不存在」的 id，DB 永遠沒有、快取永遠 miss，每次都打 DB；惡意輪詢會直接打爆 DB。
- 本專案：DB 回 `ClaimNotFoundException` 時，寫入 `__NULL__` sentinel，TTL 30 秒；下次同 id 直接回 404。
- sentinel 要短 TTL：真的建立資料時，最多 30 秒後就能查到。
- 其他做法：Bloom filter（先擋不存在 id）、介面層 rate limit／WAF、參數格式驗證。
- sentinel 只防「同一個 id 重複查」；攻擊者每次換新 id 仍會 miss，所以還需要 rate limit。

**延伸討論**

- 為什麼不存空物件？→ 空物件會讓「不存在」與「存在但空」難分辨；sentinel 語意明確。
- 為什麼不用 `SETNX`？→ 這裡是讀取路徑，直接 `SET ... EX` 即可。
- 快取 null 會不會造成不一致？→ 30 秒內若真的新建同 id（id 由 DB 產生，機率低），可接受。

**常見誤解**

- 快取 null 但 TTL 設 5 分鐘，新建資料後長時間 404。
- 只靠 sentinel，沒有 rate limit，仍被大量不同 id 打穿。

---

### Q23. 快取雪崩（avalanche）怎麼防？

**重點**

- 雪崩：大量 key 在同一時間過期（或 Redis 重啟），所有請求同時回 DB。
- 本專案：TTL 加 0–60 秒 jitter，把過期時間打散。
- 其他做法：多層快取（local + Redis）、Redis 叢集／哨兵、DB 限流與斷路器、快取預熱。
- jitter 只解決「同時過期」，不解決「Redis 整個掛掉」；後者要靠降級與容量規劃。

**延伸討論**

- jitter 放前端還是後端？→ 寫入快取時就決定 TTL（後端），不要讓 client 決定。
- TTL 越長越好嗎？→ 越長越省 DB，但越不新鮮；要跟一致性需求一起看。

**常見誤解**

- 所有 key 都用固定 5 分鐘 TTL，整批同時過期。
- 以為 jitter 可以取代降級機制。

---

### Q24. 快取擊穿（breakdown）是什麼？

**重點**

- 擊穿：**單一熱門 key** 過期瞬間，大量併發請求同時 miss，全部回 DB。
- 解法：single-flight／mutex（只有一個請求回 DB，其他等結果）、邏輯過期（value 內放到期時間，背景非同步更新）、熱 key 不設 TTL。
- 與雪崩差別：雪崩是「很多 key 同時過期」，擊穿是「一個熱 key 過期」。
- 本專案尚未處理；目前靠 TTL 5 分鐘 + DB 可承受。

**延伸討論**

- 為什麼不能用 `synchronized`？→ 多實例無效；要用 Redis `SET NX` 或分散式鎖。
- 邏輯過期會不會讀到舊值？→ 會，但換來不阻塞；適合可容忍短暫舊值的資料。

**常見誤解**

- 把擊穿與雪崩混為一談。
- 用 JVM 鎖處理跨實例的熱 key。

---

### Q25. 快取與 DB 的一致性怎麼談？

**重點**

- cache-aside 的寫入順序：**先更新 DB、再刪快取**（不是更新快取）。
- 先刪快取再更新 DB：刪完到更新完成之間，其他請求會把舊值載回快取，留下長時間舊資料。
- 刪快取失敗：可重試、延遲雙刪（更新後延遲幾百 ms 再刪一次）、或用 outbox／binlog 補償。
- 本專案在寫入（`PATCH`／`assign`）commit 後刪除快取（見第五節）；殘留競態窗口仍在（下述），延遲雙刪未做。
- 讀寫競態：更新 DB → 刪快取 → 另一個讀請求在「刪除前」讀到舊 DB 並在「刪除後」寫回快取，仍可能短暫舊值；延遲雙刪可降低窗口。

**延伸討論**

- 為什麼是刪快取而不是更新快取？→ 更新快取要處理併發寫入順序，刪除讓下次讀自然回源。
- 可以接受最終一致嗎？→ 看業務；案件查詢通常可接受秒級～分鐘級舊值，但給付金額不行。
- 多實例有差嗎？→ 刪的是 Redis 共享 key，多實例一致；若是 local cache 就要另外處理。

**常見誤解**

- 「先刪快取再寫 DB」還說保證一致。
- 寫入後只在單一實例清 local cache。

---

### Q26. 怎麼測試快取？

**重點**

- Testcontainers 同時起 MySQL 與 Redis；`@ServiceConnection` 自動注入連線資訊，不用手寫 `@DynamicPropertySource`。
- 測 hit／miss 用 Micrometer counter 的**差值**，不要斷言絕對值（同 context 的測試會累加）。
- 測 TTL：`getExpire` 落在 295–361 秒（300 + jitter）。
- 測穿透：第二次查不存在 id 要走 `null_hit`，且 Redis 值是 `__NULL__`、TTL ≤ 30 秒。
- 測壞資料：手動塞 `{broken-json`，驗證被刪除並回源重寫。
- **陷阱**：`@Transactional` 測試只回滾 MySQL，不會回滾 Redis；測試前要清 `claim:v1:*`，否則測試順序會影響結果。

**延伸討論**

- 為什麼 counter 用差值？→ `MeterRegistry` 是 context 級別，測試之間會共用。
- 為什麼不 mock Redis？→ 快取行為（TTL、sentinel、序列化）就是重點，mock 掉就測不到。
- `@ServiceConnection` 對 `GenericContainer` 有效嗎？→ 有效，Boot 用 image repository（`redis`）比對；用 `com.redis:testcontainers-redis` 的 `RedisContainer` 則是型別比對。

**常見誤解**

- 只測「有寫入 Redis」，沒測 TTL、sentinel、壞資料。
- 在 `@Transactional` 測試裡假設 Redis 會跟著回滾。

---

### 實測數據

| 項目 | 結果 |
|---|---|
| 測試總數 | 46 支全綠 |
| hit／miss | 第二次 GET：miss +1、hit +1 |
| 穿透 | 不存在 id 第二次回 404；`__NULL__`、TTL ≤ 30 秒 |
| TTL | 295–361 秒（300 + 0–60 jitter） |
| 壞資料 | 塞 `{broken-json` → 自動刪除並回源，重新寫入含 `claimNo` |
| Redis 故障 | 設計為記 `redis_error` 並 fallback DB（未做 Chaos 測試） |
| 測試容器 | MySQL 8.4 + Redis 7.4；`RedisContainer`（`com.redis:testcontainers-redis:2.2.4`）+ `@ServiceConnection` |

> 已知限制：熱 key 擊穿未處理；列表查詢未快取；延遲雙刪未做。

---

## 五、快取失效與一致性

### Q27. 寫入後為什麼是「刪快取」而不是「更新快取」？

**重點**

- cache-aside 的寫入順序：**先更新 DB，commit 後再刪快取**。
- 不更新快取的原因：兩個併發寫入的「更新快取」順序可能跟 DB commit 順序相反，留下舊值；刪除則讓下一次讀自然回源，沒有排序問題。
- 為什麼不能「先刪快取再更新 DB」：刪完到 DB 更新完成之間，其他讀請求會 miss、讀到舊 DB 值，再把舊值寫回快取，造成更長的舊資料窗口。
- 刪除失敗時：交易已 commit，不能回滾；記 warn，靠 TTL（5 分鐘）保底，必要時重試或 outbox／binlog 補償。
- 刪除不是「保證一致」，只是把不一致窗口縮到最短（通常毫秒級）。

**延伸討論**

- 更新快取會怎樣？→ 兩個寫入交錯時，較晚 commit 的值可能被較早的值覆蓋，除非用版本號做條件寫入。
- TTL 的角色？→ 最後一道保險；任何失效機制失效時，資料最多舊 TTL 這麼久。
- 可以接受最終一致嗎？→ 案件查詢多半可以；給付金額、餘額不行，應直接讀 DB 或用更強的機制。

**常見誤解**

- 先刪快取再更新 DB，還說不會有舊值。
- 把「刪快取失敗」當成寫入失敗而 rollback 業務交易。

---

### Q28. 什麼時候刪？交易內還是 commit 後？

**重點**

- **commit 後刪**（本專案）：用 `@TransactionalEventListener(phase = AFTER_COMMIT)`。
- 交易內刪的競態：刪除後、commit 前，另一個讀請求 miss → 讀 DB 看到舊值（新值還沒 commit）→ 把舊值寫回快取；commit 後快取就是舊的。
- rollback 時：`AFTER_COMMIT` 不會觸發，所以不會白刪；快取與 DB 都維持原值。
- listener 在 commit 後同步執行（同一執行緒），所以回應送出前已完成刪除。
- 刪除失敗已無法回滾交易；catch `DataAccessException`、記 warn，靠 TTL。

**延伸討論**

- 用 `@EventListener` 會怎樣？→ 交易還沒 commit 就刪，會出現上面的競態；rollback 時也會白刪。
- 用 `TransactionSynchronization` 可以嗎？→ 可以，`AFTER_COMMIT` 本質就是它；事件寫法比較乾淨、可測試。
- listener 裡再開交易可以嗎？→ 可以但不必要；刪 Redis 不需要 DB 交易。
- 沒有交易時發布事件？→ 預設不執行；需要時加 `fallbackExecution = true`。

**常見誤解**

- 在 `@Transactional` 方法裡直接 `redis.delete()` 就宣稱一致。
- 把 `AFTER_COMMIT` 的例外往外丟，讓呼叫端以為業務失敗（其實已 commit）。

---

### Q29. 為什麼用事件，而不是直接在 `ClaimService` 呼叫快取？

**重點**

- `ClaimCacheService` 已經依賴 `ClaimService`（miss 回源）；若 `ClaimService` 再依賴 `ClaimCacheService`，就是循環依賴。
- 事件讓方向變成單向：domain 只說「案件變了」，快取層自己決定怎麼處理。
- 事件只帶 `claimId`：不把 entity 或 DTO 放進事件，避免 listener 拿到過期資料、也避免洩漏領域物件。
- `ClaimService` 的三個寫入點：`changeStatus`、`assign` 發布事件；`create` 不用（新 id 沒有快取）。

**延伸討論**

- 事件遺失怎麼辦？→ 同步的 Spring event 不會「遺失」，但 listener 失敗不影響交易；需要可靠性就改 outbox／訊息佇列。
- 事件可以非同步嗎？→ `@Async` + `AFTER_COMMIT` 可降低延遲，但要注意執行順序與執行緒池滿。
- 多個 listener 可以嗎？→ 可以，例如快取失效 + 搜尋索引更新，彼此獨立。

**常見誤解**

- 為了省事讓 service 互相注入，形成循環依賴。
- 事件裡放整個 entity，listener 在交易外讀 lazy 關聯爆炸。

---

### Q30. 刪快取就保證一致嗎？殘留的競態窗口

**重點**

- 仍有窗口：讀請求 R 在寫入 W commit 前讀到舊值 → W commit 並刪快取 → R 才把舊值寫回快取。
- 結果：快取舊到 TTL 為止（最長 5 分鐘）。
- 緩解：
  1. 延遲雙刪：commit 後刪一次，延遲約 300–500 ms 再刪一次。
  2. 值帶版本號：寫回快取前比對版本（`SET` 條件式），舊版本不能覆蓋。
  3. 縮短 TTL（代價是 miss 變多）。
  4. 讀取時 single-flight，避免大量併發補同一把 key。
- 本專案目前只做「commit 後刪一次」，殘留窗口靠 TTL 收斂；延遲雙刪列為後續。

**延伸討論**

- 延遲雙刪的延遲怎麼選？→ 依「最慢的讀請求 + 寫請求」估計；太短沒用、太長增加刪除次數。
- 雙刪能完全解決嗎？→ 不能保證 100%，只是把窗口縮小；要更強就得版本號或直接讀 DB。
- 為什麼不鎖住讀取？→ 會把快取變成瓶頸，失去加速意義。

**常見誤解**

- 說「刪快取後一定一致」。
- 只用 TTL 卻設很長（例如 24 小時）。

---

### Q31. 刪除失敗、Redis 掛掉怎麼辦？

**重點**

- 刪除失敗：交易已 commit，回應仍應成功；記 warn／metric，靠 TTL 保底。
- Redis 整台掛掉：讀取降級 DB（已實作）；寫入照常，因為失效只是 `DEL`。
- 想要更強：把「待刪 key」寫進 outbox，背景重試；或用 binlog（Canal／Debezium）訂閱變更後刪快取。
- 取捨：快取是加速器，不該成為寫入可用性的單點。

**延伸討論**

- 為什麼不用 Redis 交易／Lua 保證刪除？→ 刪除是單一 `DEL`，不需要；重點是時機與失敗處理。
- 重試會不會刪錯？→ key 只帶 id，重試冪等。
- 監控什麼？→ eviction 失敗次數、cache hit ratio、DB QPS 變化。

**常見誤解**

- Redis 掛掉就讓寫入 API 500。
- 刪除失敗完全沒有 log／metric，線上無法發現。

---

### Q32. 多實例與 local cache 有什麼不同？

**重點**

- 本專案快取在 Redis：多實例共用同一份，任一個實例刪 key，全部實例都看得到。
- 若加 local cache（Caffeine）：每個實例各有一份，刪 Redis 不會清掉別人的 local cache。
- local cache 失效：pub/sub 廣播、版本號、或很短的 TTL；通常用「Redis 為 L2、local 為 L1 + 短 TTL」。
- 多實例下有狀態的東西（local cache、in-memory session）都要額外設計，不能只靠單機同步。

**延伸討論**

- 兩層快取好處？→ L1 擋熱 key、降低 Redis 網路往返；代價是一致性更難。
- 什麼資料適合 L1？→ 變動少、可容忍秒級舊值（設定檔、代碼表）。
- 為什麼本專案不加？→ 現階段單實例，先把 Redis 一致性講清楚。

**常見誤解**

- 多實例只清自己 JVM 的 local cache。
- 以為 Redis 快取等於 local cache 也一致。

---

### 實測數據

| 項目 | 結果 |
|---|---|
| 測試總數 | 51 支全綠（+5） |
| 狀態變更 | PATCH 成功 → key 被刪 → 下次 GET 回新狀態並重新快取 |
| 派案 | POST assign → key 被刪 → 下次 GET 看到 `assignee` |
| 失敗轉移 | 409 → 交易 rollback → 快取保留原值 `SUBMITTED` |
| 明確 rollback | `TransactionTemplate` 丟例外 → listener 不觸發、key 仍在 |
| 機制 | `ClaimChangedEvent` + `@TransactionalEventListener(AFTER_COMMIT)` |
| 殘留風險 | 讀寫競態窗口仍在，靠 TTL 5 分鐘收斂；延遲雙刪未做 |

---

## 六、SQL 效能與索引實測

### Q33. 複合索引為什麼是 `(status, created_at)`？實測差多少？

**重點**

- 查詢是 `WHERE status = ? ORDER BY created_at DESC LIMIT 20`：**等值欄在前、排序欄在後**。
- 5 萬筆資料（各狀態約 1 萬筆）加索引前：`type=ALL`、`Extra=Using where; Using filesort`，全表掃 5 萬列 → 排序；`EXPLAIN ANALYZE` 約 **129 ms**。
- 加 `idx_claim_status_created_at (status, created_at)` 後：`type=ref`、`key_len=82`、`Extra=Backward index scan`，只讀 20 列就停；約 **3.49 ms（約 37 倍）**。
- ASC 索引就能服務 `ORDER BY ... DESC`（反向掃描）；只有混合方向（`a ASC, b DESC`）才需要降序索引。
- `(created_at)` 索引另外用於深分頁與 keyset 實驗。

**延伸討論**

- `key_len=82` 怎麼來：`status VARCHAR(20)` × utf8mb4 4 bytes = 80，加可變長度 2 bytes = 82 → 查詢只用到索引第一欄 `status`；`created_at` 負責排序，不在 `key_len` 內。
- 「覆蓋索引」：查詢欄位都在索引裡就不回表；本查詢要 `claim_no` 等欄位，仍會回表（但只回 20 筆）。

**常見誤解**

- 以為建立索引後查詢一定快；實際要看選擇性、回表次數與 offset 大小。
- 以為 `DESC` 排序一定要降序索引。

---

### Q34. `EXPLAIN` 與 `EXPLAIN ANALYZE` 要看什麼？

**重點**

- `EXPLAIN` 重點欄位：`type`（ALL 全表／ref 等值索引／range 範圍／index 全索引）、`possible_keys`／`key`、`key_len`、`rows`（估計）、`filtered`（估計百分比）、`Extra`。
- `Extra` 警訊：`Using filesort`、`Using temporary`；好的訊號：`Using index`（覆蓋索引）、`Backward index scan`。
- `EXPLAIN ANALYZE` 是實際執行：看 `actual time=A..B`、`actual rows` 與 `loops`；`rows` 落差大代表統計失真或查詢沒篩乾淨。
- 對照「讀了多少列」與「回傳幾列」：差距大就是索引或條件沒選對。
- 實測表的 `rows` 是估計（例如 5 萬筆實驗估計 18426、實際 10000）；可 `ANALYZE TABLE` 讓統計收斂，但最終以 `EXPLAIN ANALYZE` 為準。

**常見誤解**

- 只看 `EXPLAIN` 的 `rows` 就下定論。
- 把 `type=index` 當成全表掃描（它仍是掃索引，只是掃全部索引項目）。

---

### Q35. 深分頁 `OFFSET` 為什麼慢？keyset 怎麼改？

**重點**

- `LIMIT 20 OFFSET 9900` 要先掃過並丟棄 9,900 列，成本 O(offset)。
- 10,000 筆實測：計畫是 `Table scan` → `Sort`（排序輸入 9,920 列）→ `Limit/Offset`，約 **7.0–7.3 ms**。
- 強制用 `idx_claim_created_at`（`FORCE INDEX`）反而更慢：掃 9,920 筆索引、每筆回表取 `claim_no`／`status`，約 **31.6 ms**——**有索引不一定比較快**，回表成本是關鍵。
- keyset 改寫：用上一頁最後一筆的 `(created_at, id)` 當 cursor：

```sql
WHERE created_at < ?
   OR (created_at = ? AND id < ?)
ORDER BY created_at DESC, id DESC
LIMIT 20
```

- 實測（cursor `created_at = 2026-12-15 03:20:04.067685`, `id = 9920`）：`Index range scan (reverse)`，只讀 **20 列**、約 **0.13 ms**（7.3 ms → 0.13 ms，約 57 倍）。
- 代價：keyset 不能跳頁，適合「下一頁／載入更多／時間軸」；後台表格要跳頁仍得用 offset。
- `COUNT(*)` 另一次成本：Spring Data 的 `Page` 會多發 count；可用 `Slice`（只回 `hasNext`）或快取總數。

**延伸討論**

- 正確 cursor 要在同一份 `ORDER BY` 下取得，例如 `SELECT created_at, id FROM claim ORDER BY created_at DESC, id DESC LIMIT 1 OFFSET 9919`；不要自己用時間推算。用錯 cursor（比表中最舊資料還舊）會回 0 列、誤判 keyset 無效。
- 排序一定要有唯一鍵當 tie-breaker（本專案用 `id`），否則同時間資料翻頁會重複或遺漏。
- 本專案目前列表 API 仍用 offset 分頁（已知限制）；keyset 只在實驗中驗證。

**常見誤解**

- 說 `LIMIT 100000, 20` 只掃 20 列。
- 分頁排序只看 `created_at`、沒有 tie-breaker。
- 以為 offset 查詢慢就一定要加索引。

---

### Q36. 函式包住欄位（non-sargable）為什麼用不到索引？

**重點**

- `WHERE DATE(created_at) = CURDATE() - INTERVAL 1 DAY`：欄位被函式包住，MySQL 必須逐列計算日期，無法用索引範圍定位。
- 改寫成對常數運算的範圍條件：`WHERE created_at >= ? AND created_at < ?`，索引才能做 range scan。
- 10,000 筆實測（資料全在當天，所以查「昨天」才看得出差異）：
  - `DATE(created_at) = 昨天`：`Covering index scan` 掃 **10,000 列**，約 **6.55 ms**。
  - `created_at >= 昨天 AND created_at < 今天`：`Covering index range scan` 掃 **0 列**，約 **0.01 ms**。
- 若資料都集中在「今天」，查「今天」時兩種寫法都會掃 10,000 列——**資料分佈會影響實驗結論**，測試要看對照組與實際分佈。
- 隱式轉型（`VARCHAR` 欄位與數字比較）本質相同：對欄位套用了轉換函式，索引失效。

**常見誤解**

- 以為只要欄位有索引，`WHERE DATE(col) = ?` 就會快。
- 不了解為什麼自己的測試「看不出範圍條件的好處」——資料全在同一天。

---

### Q37. 缺索引的等值查詢差多少？什麼時候該加索引？

**重點**

- 缺索引：`WHERE policy_no = 'POL...'` 走 `Table scan` + `Filter`，10,000 列只為回 20 列，約 **3.84 ms**。
- 加 `idx_demo_policy_no` 後：`Index lookup` 直接讀 **20 列**，約 **0.07 ms（約 55 倍）**。
- 但這個索引量完就刪了：目前沒有「依保單號查詢」的 API 或查詢路徑，**不為假想需求建索引**。
- 每個索引都有成本：INSERT／UPDATE 要維護 B+ tree、佔空間與 buffer pool、讓優化器選擇更多。
- 未來真的加 API 時，再用新的 Flyway migration（`V6__*.sql`）正式建立。

**延伸討論**

- InnoDB 用 B+ tree；主鍵是聚簇索引，二級索引葉節點存主鍵，查非索引欄位要回表。
- 最左前綴：`(status, created_at)` 在沒有 `status` 條件時，`created_at` 無法單獨用於過濾或排序。
- 選擇性（selectivity）：欄位值重複度高（如性別、狀態）只建單欄索引效益有限，常需複合索引。

**常見誤解**

- 以為「加索引」是免費的效能升級。
- 以為索引選擇性不重要，反正有索引就會用。

---

### Q38. 慢 SQL 排查的順序是什麼？

**重點**

1. 用 `EXPLAIN ANALYZE` 看實際執行，不要只看估計。
2. 比對 `actual rows` 與回傳列數；差距大就是沒篩乾淨。
3. 先找 `type=ALL`、`Using filesort`、`Using temporary`。
4. 看 `filtered`／選擇性是否太差，或條件是否 non-sargable。
5. 欄位是否被函式或隱式轉型包住 → 改寫條件讓索引可用。
6. 深分頁 → 評估 keyset。
7. 有索引仍慢 → 看回表次數；考慮覆蓋索引或改寫查詢。
8. 同一份資料、同一組參數重測，記錄 before／after。

**常見誤解**

- 只看 `EXPLAIN` 的 `rows`、不實際跑 `ANALYZE`。
- 加了索引沒變快，就再堆更多索引。

---

## 七、給付冪等與併發（W3 D15）

### Q39. 給付 API 為什麼需要 `Idempotency-Key`？狀態機或樂觀鎖不夠嗎？

**重點**

- 冪等（idempotency）：同一個請求重送多次，**效果等於送一次**。給付是「非冪等的副作用」，逾時重試若沒有冪等鍵，可能重複付款。
- 狀態機只能擋「已 `PAID` 再給付」，回 409；但它分不出「client 逾時重送同一個請求」和「另一個新請求」。前者應回 200 同一筆結果（重放），後者才該 409。
- 樂觀鎖／悲觀鎖只防**同時**寫入的 lost update，對「事後重送」沒有記憶；`@Version` 衝突後 client 重試反而可能造成第二次給付。
- 本專案：`POST /api/v1/claims/{id}/payout`，header `Idempotency-Key` 符合 `^[A-Za-z0-9_-]{1,64}$`；無 body，給付金額 = 案件理賠金額。
- 回應 `PayoutResponse`：`payoutId`、`claimId`、`idempotencyKey`、`amount`、`payoutStatus`、`paidAt`、`claimStatus`、`claimVersion`。

**延伸討論**

- 同 key 重送 → 200，回**第一次寫入的** `payoutId`、`amount`、`paidAt`（不是當場重算）；不同 key → 409 `CLAIM_ALREADY_PAID`。
- 缺 header → 400 `INVALID_REQUEST`；格式不符（空白、超過 64 字元）→ 400 `INVALID_IDEMPOTENCY_KEY`。
- 冪等鍵由 client 產生（例如 UUID）；key 的 scope 是「同一個案件」而不是全域。
- 若未來 request 有 body，還要比對 request hash，避免同 key 帶不同內容。

**常見誤解**

- 以為有 `@Version` 或 `status = PAID` 檢查就不用冪等鍵。
- 重放時重新產生 `paidAt` 或重算金額（這樣就不是冪等）。

---

### Q40. 為什麼 `claim_payout` 要兩個 unique key？

**重點**

```sql
UNIQUE KEY uk_claim_payout_claim (claim_id)
UNIQUE KEY uk_claim_payout_idem  (claim_id, idempotency_key)
```

- `uk_claim_payout_claim`：一案最多一筆給付。不同 key 的第二筆由 **DB 層**擋下，不只靠 service 的先查再寫。
- `uk_claim_payout_idem`：同案同 key 不重複寫入；用 `(claim_id, idempotency_key)` 而非全域 `idempotency_key`，因為 key 由 client 產生，不同案可能剛好用同一個 key。
- 「先 `findByClaimId` 再 insert」是快速路徑，**有 TOCTOU 競態**：兩個交易可能同時查到沒有、同時 insert。Unique constraint 是最後防線，決定誰是贏家。
- 交易失敗時 payout insert 與 claim 狀態更新一起 rollback，不會留下孤兒 payout。

**延伸討論**

- 只留 `(claim_id, idempotency_key)` 可以嗎？→ 不行：不同 key 的兩筆都符合 unique，一案可能被給付兩次。
- 只留 `claim_id` 可以嗎？→ 可以擋重複，但 schema 說不出「哪個 key 付的」；而且同 key 重放必須查得到原 key 才能比對。
- 是否要 FK 到 `claim`？→ 目前沒有；與稽核表不同，給付是業務資料，正式系統通常會加 FK 或由應用維護參照完整性。

**常見誤解**

- 只靠 service 的 `if (exists) throw`，忽略了兩個執行緒同時通過檢查。
- 把冪等鍵當成全域唯一（跨案件共用 key 就撞）。

---

### Q41. 同 key 重放為什麼要回「第一次的 payout」？

**重點**

- 冪等要求的是「結果相同」：同 key 呼叫第二次，必須回同一個 `payoutId`、`amount`、`paidAt`、`payoutStatus`。
- 實作：`findByClaimId` 找到既有 payout → 比對 key：
  - 相同 → `replayOrReject` 從既有 row 組 `PayoutResponse`（claim 的 `status`／`version` 重新查）。
  - 不同 → 丟 `ClaimAlreadyPaidException` → 409 `CLAIM_ALREADY_PAID`。
- 重放只讀 DB，不寫任何資料、不寫稽核、不發 `ClaimChangedEvent`。
- 給付成功時走 `ClaimService.changeStatus(APPROVED → PAID)`：同一交易內更新案件、寫一筆 `PAID` 稽核、commit 後刪快取。

**延伸討論**

- `paidAt` 為什麼取第一次寫入的值？→ 重放若用 `now()`，每次回應都不同，client 無法用它做對帳或判斷是否同一筆。
- 重放時 claim 狀態再查一次？→ 回應要帶 `claimStatus`／`claimVersion`，直接讀目前值即可；給付後不應再被其他狀態轉移改變。
- 重放會 bypass 狀態機嗎？→ 不會改狀態，只是回讀既有結果；`PAID` 本身也不能再轉去別的狀態。

**常見誤解**

- 重放時再跑一次 `doPayout` 靠 unique 失敗來回傳。
- 重放也寫一筆稽核（變成同一次給付 2 筆紀錄）。

---

### Q42. `PayoutService` 為什麼刻意不加 `@Transactional`？

**重點**

- 若整個 `payout()` 是一個交易，insert 撞 unique 後 Spring／Hibernate 會把交易標成 **rollback-only**；catch 之後在同一交易內重查贏家，查不到或 commit 時丟 `UnexpectedRollbackException`。
- 本專案：`payout()` 本身**沒有**交易；每次嘗試用 `TransactionTemplate.execute` 開一個交易，失敗就整個 rollback；catch 在交易**外**接住，再用新查詢找贏家。
- catch 的例外：`DataIntegrityViolationException`（unique 撞鍵）、`ObjectOptimisticLockingFailureException`（樂觀鎖輸了）、`InvalidClaimStatusTransitionException`（對方已改狀態）。
- 重查贏家：找得到 → 同 key 重放、不同 key 回 `CLAIM_ALREADY_PAID`；找不到 → 把原例外往外丟（例如尚未 `APPROVED` 回 409 `INVALID_STATUS_TRANSITION`、查無案件回 404）。
- 交易內順序：**先 insert payout 並 `flush`**，讓 unique 最早決定贏家；再 `changeStatus(PAID)`，status 更新、稽核、事件都在同一個交易，任何一步失敗全部 rollback。

**延伸討論**

- 為什麼不用 `REQUIRES_NEW`？→ 需要把每次嘗試的交易邊界切開、且例外接在交易外；`TransactionTemplate` 讓範圍顯式可見，也避免 self-invocation 導致 `@Transactional` 失效。
- catch `InvalidClaimStatusTransitionException` 的原因？→ 併發下對方交易可能已完成，自己讀到的狀態已不是 `APPROVED`；重查 payout 就能分辨是「重複請求」還是真的非法狀態。
- 為什麼先把 `ClaimNotFoundException` 留著不 catch？→ 找不到案件不是併發落敗，直接 404 才對。
- 這是樂觀重試還是悲觀鎖？→ 比較像「DB unique constraint + 失敗後重查」；沒有先鎖，靠資料庫約束仲裁。

**常見誤解**

- 把 `@Transactional` 加在 `payout()` 外層，然後 catch `DataIntegrityViolationException` 繼續用同一個交易。
- 先改 claim 狀態再 insert payout（狀態先被改掉，才發現已給付）。

---

### Q43. 給付併發測試怎麼寫？同 key 與不同 key 的預期差在哪？

**重點**

- 兩支測試都**不加 `@Transactional`**：seed 資料要真的 commit 給其他執行緒看；重複鍵例外也不能被測試交易吞掉。
- 起跑閘門：`CountDownLatch start = new CountDownLatch(1)`，10 個 `ExecutorService` 執行緒 `start.await()` 後同時打 `payoutService.payout(...)`；`start.countDown()` 放行。
- 同 key 10 執行緒：全部成功，`payoutId`／`paidAt` 集合大小都是 1；DB 只有 1 筆 payout、3 筆稽核（`UNDER_REVIEW`、`APPROVED`、`PAID`）、claim `version = 3`。
- 不同 key 10 執行緒：只有 1 個成功，其餘 9 個都是 `ClaimAlreadyPaidException`；DB 仍只有 1 筆 payout。
- 併發測試需要 `RedisTestcontainers`：給付 commit 後會發 `ClaimChangedEvent`，cache listener 會連 Redis。
- 測試的 lambda 若沒回傳值會被編譯成 `Runnable`，`run()` 不能拋 checked exception → `InterruptedException` 要在 lambda 內 catch 並還原 interrupt flag（有回傳值的 lambda 才是 `Callable`，可往外拋）。

**延伸討論**

- 為什麼不放 `CyclicBarrier` 在讀取後？→ `payout()` 是 service 對外入口，沒有 hook；改靠 DB unique constraint 仲裁，較接近真實 HTTP 併發。
- 同 key 的競賽也會撞 unique 嗎？→ 會；落敗執行緒在 catch 後重查贏家、比對 key 相同 → 回同一筆 payout。
- 測試 assertion 也要驗稽核筆數？→ 是，確保落敗交易沒有多寫稽核、也沒有把狀態改兩次。

**常見誤解**

- 只在測試裡同步起跑，卻沒驗 DB 筆數與稽核筆數。
- 以為同 key 併發也只能有 1 個請求成功（其實全部應回 200 同結果）。

---

### 實測數據

| 項目 | 結果 |
|---|---|
| 測試總數 | 59 支全綠（原 51＋整合 6＋併發 2） |
| 序列整合測試 | `ClaimPayoutIntegrationTest`：6 支（成功＋重放、不同 key 409、缺 header 400、非法 key 400、非 APPROVED 409、未知 id 404） |
| 併發測試 | `ClaimPayoutConcurrencyTest`：2 支 |
| 同 key 10 執行緒 | 全部成功、`payoutId`／`paidAt` 一致；`claim_payout` 1 筆、稽核 3 筆、`version = 3` |
| 不同 key 10 執行緒 | 1 成功、9 個 `CLAIM_ALREADY_PAID`；`claim_payout` 1 筆、稽核 3 筆、`version = 3` |
| 時間精度 | `LocalDateTime.now().truncatedTo(ChronoUnit.MICROS)`，記憶體與 MySQL `DATETIME(6)` 一致 |
| 已知限制 | 無真實金流／出款檔；idempotency key 無過期清理；未來若有 body 需加 request hash |

---

## 八、容器化（W3 D16）

### Q44. 為什麼用 multi-stage build？builder 和 runtime 差在哪？

**重點**

- **builder**：`maven:3.9-eclipse-temurin-21`，有 JDK 21＋Maven，負責 `mvn package` 產出 fat jar。
- **runtime**：`eclipse-temurin:21-jre-jammy`，只有 JRE；只從 builder 複製 `target/*.jar`。
- 最終 image **不含** Maven、JDK、原始碼、`~/.m2` 依賴快取與編譯產物，所以更小、套件更少、攻擊面更小。
- 本專案實測 final image `claim-service:0.2.0` 約 **356 MB**；若用單一 Maven image 當執行環境，會多帶 JDK、Maven 與整個依賴快取，通常再大數百 MB。
- `COPY --from=builder /workspace/target/*.jar /app/app.jar`：`*.jar` 不會選到 `.jar.original`。

**延伸討論**

- builder 的 image 不會被刪掉，仍佔本機磁碟；但它不會進 final image，也不該推到 production registry。
- runtime 用 `eclipse-temurin:21-jre-jammy`（glibc）而非 alpine（musl），避免 native library／字型／DNS 行為差異。
- distroless 更小、更安全，但沒有 shell 與 `useradd`，除錯較難；學習階段先選 JRE＋一般 base。
- production 應 pin 具體版本或 digest，不要長期依賴 `21-jre-jammy` 這種 rolling tag。

**常見誤解**

- 以為 multi-stage 會讓「建置變快」——它主要讓**最終 image 變小**；建置時間反而可能因 cache 設計而變化。
- 把 `COPY . .` 放在依賴下載之前，導致每次改程式都重抓依賴。

---

### Q45. Docker layer cache 怎麼安排？`.dockerignore` 的作用？

**重點**

- Dockerfile 每個指令是一層；某層內容變了，**它與後面所有層**都要重建。
- 本專案順序：

```dockerfile
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests package
```

- `pom.xml` 很少變 → 依賴層可重用；只改 `src` 時只重跑 `package`。
- 實測：第一次 build **789.8 秒**（image pull 約 246＋112 秒、`go-offline` 509.7 秒）；只改 `src` 後 `package` 層 **5.8 秒**。
- `.dockerignore` 排除 `target/`、`.git/`、IDE 設定、`docs/`、`http/` 等，build context 只有 **116.98 kB**，上傳與掃描都更快。
- `target/` 一定要排除：本機已編譯的 class／jar 不該蓋掉容器內重新編譯的結果。

**延伸討論**

- `dependency:go-offline` 會先抓依賴與 plugin，但不保證 100% 完整；若 builder 階段找不到 artifact，可改成先跑一次完整 `package` 或使用 BuildKit cache mount（`--mount=type=cache,target=/root/.m2`）。
- 為什麼不用 wrapper？→ builder 用官方 Maven image 最簡單；若堅持 wrapper，需先複製 `.mvn/`、`mvnw`，且 base 要自己裝 Maven。
- 層數不是越少越好：可讀性與 cache 命中率更重要。

**常見誤解**

- 把所有東西 `COPY . .` 後才 `mvn package`，失去依賴 cache。
- 以為 `.dockerignore` 只影響速度，不影響正確性（它也會避免把本機 `target/`、密鑰檔帶進 image）。

---

### Q46. 為什麼容器要用 non-root？怎麼驗證？

**重點**

- 預設容器使用者是 root；應用被 RCE 或依賴漏洞利用時，root 可寫入整個容器檔案系統、安裝工具、嘗試橫向移動。
- Dockerfile 建立系統使用者並切換：

```dockerfile
RUN groupadd --system --gid 1001 app \
 && useradd --system --uid 1001 --gid app --no-create-home --shell /usr/sbin/nologin app

COPY --from=builder --chown=app:app /workspace/target/*.jar /app/app.jar
USER app
```

- `--chown=app:app` 讓 jar 可讀；`USER app` 之後的指令與啟動程序都以 uid 1001 執行。
- 驗證：`docker exec claim-app id` → `uid=1001(app) gid=1001(app) groups=1001(app)`。
- Kubernetes 可再加 `securityContext.runAsNonRoot: true`、`allowPrivilegeEscalation: false`、`readOnlyRootFilesystem: true`。

**延伸討論**

- non-root 能防容器逃逸嗎？→ 不能保證；它降低「容器內被利用後的影響」，逃逸要靠 runtime／kernel 修補與其他隔離。
- 為什麼用固定 uid 1001？→ 方便 volume 權限與 Kubernetes `runAsUser` 對齊；隨機 uid 會讓共享檔案權限難處理。
- Spring Boot 需要寫入哪些路徑？→ 預設 temp dir（`/tmp`）；若要 `readOnlyRootFilesystem`，需另外掛 writable volume 給 temp／log。

**常見誤解**

- 只寫 `USER app` 但沒有建立使用者（image 建不起來）。
- 以為 non-root 就等於「容器安全」——還有 image 掃描、最小基底、唯讀檔案系統、網路政策。

---

### Q47. JRE 與 JDK 差在哪？容器內怎麼連宿主機的 MySQL／Redis？

**重點**

- JDK＝JRE＋編譯器（`javac`）＋`jshell`＋診斷工具；JRE 只有執行期（JVM＋核心 class library）。
- Spring Boot fat jar 只需要 `java -jar`，所以 runtime 用 JRE 就夠；編譯留給 builder。
- D16 是單一 app 容器，MySQL／Redis 仍由宿主機的 Compose 提供；用 Docker Desktop 的 `host.docker.internal` 連線：

```bash
-e DB_URL='jdbc:mysql://host.docker.internal:3306/claim?...'
-e REDIS_HOST=host.docker.internal
```

- 覆寫 `DB_URL` 時要保留原本的 query string（`serverTimezone`、`characterEncoding`、`allowPublicKeyRetrieval`），否則時間與編碼行為會變。
- D17 會把 app 放進同一個 Compose network，屆時改用 service name（`mysql`、`redis`）與 `depends_on: condition: service_healthy`。

**延伸討論**

- 為什麼不用 `localhost`？→ 容器內的 `localhost` 是容器自己，不是宿主機。
- Linux 上沒有 `host.docker.internal`（Docker Desktop 才有）；原生 Linux 需用 `--add-host=host.docker.internal:host-gateway` 或 host 網路。
- image 內需要 `curl` 做 healthcheck 嗎？→ 不一定要；D17 可用 Spring Actuator 的 health endpoint，或加裝最小工具，但要權衡 image 大小。

**常見誤解**

- 在容器內用 `localhost:3306` 連宿主機 MySQL。
- 以為 JRE image 不能跑 Spring Boot（只要不編譯就可以）。

---

### 實測數據

| 項目 | 結果 |
|---|---|
| 第一次 build | 789.8 秒（base image pull 約 246＋112 秒、`dependency:go-offline` 509.7 秒） |
| 只改 `src` 後重建 | `package` 層 5.8 秒（依賴層 cache 命中） |
| build context | 116.98 kB（`.dockerignore` 生效） |
| final image | `claim-service:0.2.0`，約 356 MB |
| 啟動驗證 | `/actuator/health` 全部 `UP`（MySQL、Redis 7.4.12） |
| 非 root | `docker exec claim-app id` → `uid=1001(app) gid=1001(app)` |
| 已知限制 | 單容器手動 `docker run`；app 尚未進 Compose、無 JVM 記憶體旗標與 graceful shutdown（D17） |

---

## 九、Compose 全棧與容器啟動（W3 D17）

### Q48. Compose 裡為什麼用 `mysql`／`redis` 而不是 `localhost`？12-factor 體現在哪？

**重點**

- Compose 會建立 default network，**service name 就是 DNS**：app 內用 `mysql:3306`、`redis:6379`；`localhost` 在容器裡是容器自己。
- D16 單容器才需要 `host.docker.internal` 連宿主機；D17 app 進同一網路後改用 service name，不再依賴宿主機連接埠。
- 設定外部化（12-factor 的 config）：`DB_URL`、`DB_USERNAME`、`DB_PASSWORD`、`REDIS_HOST`、`REDIS_PORT`、`JAVA_TOOL_OPTIONS` 都由環境變數注入，image 不因環境不同而重 build。
- 同一份 image 可在本機 Compose、CI、正式環境執行（dev/prod parity）；logs 走 stdout（`docker logs`）、port 由容器綁定（8080）、行程可隨時停止／重啟（disposability）。
- `depends_on` + `condition: service_healthy` 只保證**啟動順序**：MySQL／Redis healthy 後才啟動 app；啟動後依賴掛掉，Compose 不會因此重啟 app。
- `restart: unless-stopped` 只處理「行程結束」，不處理「healthcheck 變 unhealthy」。

**延伸討論**

- 為什麼 MySQL／Redis 還把 3306／6379 曝露到宿主機？→ 方便本機 CLI／GUI 連線；正式環境不需要對外，應移除 `ports`。
- `depends_on` 能取代應用層重試嗎？→ 不能；正式環境仍要處理連線池初始化失敗、DB failover。
- 12-factor 的 admin process？→ Actuator 的 health／metrics 端點就是維運入口；D19 會再加 Prometheus。

**常見誤解**

- 在 app 容器內用 `localhost:3306` 連 MySQL。
- 以為 `depends_on` 會持續監控依賴，依賴死掉 app 會自動重啟。

---

### Q49. healthcheck 為什麼用 readiness？liveness 和 readiness 差在哪？

**重點**

- **liveness**：行程還活著嗎？只看 `livenessState`，**不包含 DB／Redis**。若把外部依賴放進 liveness，DB 短暫抖動會讓 orchestrator 不斷重啟容器，反而更糟。
- **readiness**：可以接流量了嗎？本專案包含 `readinessState` 與 `db`；DB 不可用時回 503，負載平衡器停止送流量。
- Redis **刻意不列入 readiness**：快取是加速器，掛掉時讀取會降級查 DB；若列入，Redis 故障會讓整個服務被判定不可用。
- `/actuator/health`（整體）仍會顯示 db、redis、diskSpace 等所有 indicator，方便除錯。
- Compose healthcheck 用 `curl -fsS http://localhost:8080/actuator/health/readiness`：`-f` 讓 HTTP 503 變成非 0；`start_period: 30s` 給 Boot 啟動（實測 8.3 秒）與 DB 連線緩衝。
- Compose 的 healthcheck **只標記狀態**：`depends_on` 在啟動時使用它；容器變 unhealthy 不會自動重啟（Kubernetes 的 readiness probe 會影響 Service endpoints，liveness probe 才會重啟）。

**延伸討論**

- 為什麼 readiness 要含 DB、liveness 不含？→ DB 是服務能否處理請求的必要條件；但它掛掉時重啟 app 也修不好，只會延長故障。
- 健康檢查要多快？→ 本專案 interval 10s、timeout 3s、retries 12；太頻繁會增加負擔，太慢則故障偵測延遲。
- Spring Boot 在 Kubernetes 會自動啟用 probes；本專案是 Compose，所以明確設 `management.endpoint.health.probes.enabled=true`。

**常見誤解**

- 把 DB／Redis 放進 liveness，造成依賴故障時容器被重啟風暴。
- 以為 Compose 的 `healthy` 會自動重啟 unhealthy 容器。

---

### Q50. 容器裡的 JVM 記憶體怎麼算？`MaxRAMPercentage` 與 `mem_limit`

**重點**

- Compose `mem_limit: 512m` 設定 cgroup 記憶體上限；JVM 預設 `UseContainerSupport=true`，會讀 cgroup 而不是宿主機總記憶體。
- `JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"` → 最大 heap 約 **384 MiB**（512 × 75%）；其餘 25% 留給 metaspace、code cache、thread stack、direct buffer、GC 等。
- 實測：`MaxHeapSize = 402653184` bytes（384 MiB）、`UseContainerSupport = true`；`docker stats` 顯示 309.4 MiB / 512 MiB（60.43%）、PIDS 34。
- 用百分比而非固定 `-Xmx`：容器 limit 調整時 heap 跟著縮放，image 與設定不用改。
- `-XX:+ExitOnOutOfMemoryError`：heap OOM 時直接結束行程，由 `restart: unless-stopped` 重啟；要和「容器被 cgroup OOMKilled」分開看（後者是整體記憶體超限，JVM 來不及處理）。
- 驗證 cgroup 上限：`docker exec claim-app sh -c 'cat /sys/fs/cgroup/memory.max'` → `536870912`。

**延伸討論**

- 75% 一定安全嗎？→ 執行緒多、direct buffer 多、或 native library 多時要調低；先用負載測試觀察 RSS 與 GC。
- 為什麼不用 `-Xmx512m`？→ 容器還有非 heap 記憶體，直接吃滿 limit 容易 OOMKilled。
- `JAVA_TOOL_OPTIONS` 與 `JAVA_OPTS` 差在哪？→ 前者 JVM 自動讀取（log 會印 `Picked up ...`），後者需 entrypoint 自己展開；exec-form entrypoint 用前者最簡單。

**常見誤解**

- 只設 `-Xmx` 卻沒設容器 limit，JVM 仍以宿主機記憶體估算。
- 把 Java heap OOM 與容器 OOMKilled 當成同一件事。

---

### Q51. Graceful shutdown 怎麼運作？為什麼 grace period 要比較長？

**重點**

- exec-form `ENTRYPOINT ["java", "-jar", ...]` 讓 Java 是 **PID 1**，`docker stop` 的 SIGTERM 直接送到 JVM。
- Spring 設定：`server.shutdown=graceful`、`spring.lifecycle.timeout-per-shutdown-phase=25s`；收到 SIGTERM 後停止接受新請求、等待進行中請求完成（最多 25s），再關閉 DataSource／連線池。
- Compose `stop_grace_period: 30s` 必須**大於**應用層 25s，讓 Spring 有時間收尾；Docker 預設只等 10 秒就 SIGKILL。
- `docker compose stop app` 會套用 service 的 `stop_grace_period`；`docker stop` 預設 10 秒，需加 `-t 30`。
- 實測 log：
  - `Commencing graceful shutdown. Waiting for active requests to complete`
  - `Graceful shutdown complete`
  - 接著 JPA `EntityManagerFactory` 關閉、Hikari `Shutdown completed`
- 若使用 shell form（`sh -c "java -jar ..."`），SIGTERM 可能只送到 shell，Java 收不到；要用 `exec java ...` 或維持 exec form。

**延伸討論**

- 有進行中請求時會怎樣？→ Tomcat 停止接收新請求，等待既有請求完成；超過 timeout 才強制關閉。
- 正式環境還要注意什麼？→ 負載平衡器的 deregistration delay 要大於 graceful timeout，否則流量還沒移走，pod 就被關了。
- `restart: unless-stopped` 與 graceful shutdown 的關係？→ 手動 stop 不會重啟；非預期結束才依 policy 重啟。

**常見誤解**

- 只設 `server.shutdown=graceful`，卻讓 Docker 10 秒就 SIGKILL。
- 用 shell form entrypoint，還以為 SIGTERM 會傳到 Java。

---

### 實測數據

| 項目 | 結果 |
|---|---|
| Compose 啟動 | `claim-mysql`、`claim-redis` healthy；`claim-app` healthy |
| `/actuator/health` | 全部 `UP`（db、redis 7.4.12、diskSpace、liveness/readiness） |
| `/actuator/health/liveness` | `{"status":"UP"}`（只有 livenessState） |
| `/actuator/health/readiness` | `db`＋`readinessState` 都是 `UP`（redis 不在 group 內） |
| 記憶體 | 309.4 MiB / 512 MiB（60.43%）、PIDS 34 |
| Heap | `MaxHeapSize=402653184`（384 MiB）、`UseContainerSupport=true` |
| 啟動時間 | `Started ClaimServiceApplication in 8.259 seconds` |
| Graceful shutdown | 03:14:30.679 commence、.682 complete；JPA／Hikari 依序關閉 |
| 重啟 | `docker compose start app` 後 readiness 回 `UP` |
| 已知限制 | Compose healthcheck 不會自動重啟 unhealthy 容器；正式環境交給 orchestrator |

---

## 十、CI/CD 與 PR 流程（W3 D18）

### Q52. GitHub Actions 有哪些核心概念？一個 workflow 怎麼組成？

**重點**

- **Workflow**：`.github/workflows/*.yml`；由 **Event** 觸發，內含一或多個 **Job**。
- **Job**：預設平行、各自在乾淨的 runner 上跑（不共用檔案系統）；用 `needs:` 才能串依賴。
- **Step**：Job 內依序執行；`uses:` 呼叫 action（如 `actions/checkout@v4`），`run:` 執行 shell 指令。
- **Runner**：`ubuntu-latest` 是 GitHub 託管的乾淨 VM；`runs-on` 指定環境。
- **Action**：可重用套件；本專案用了 `checkout`、`setup-java`、`upload-artifact`。
- 本專案：1 個 workflow（CI）、1 個 job（`build`）、6 個 step；`timeout-minutes: 20` 防測試卡死佔用 runner。
- `GITHUB_TOKEN` 由 runner 自動注入；`permissions` 控制它的權限。

**延伸討論**

- Job 之間要傳檔案？→ 用 `actions/upload-artifact`＋`download-artifact`，不是共用目錄。
- Matrix？→ 同時測多個 JDK／OS 版本；本專案 JDK 固定 21，不需要。
- 自架 runner vs GitHub-hosted？→ 自架可接內網但需自己維護與隔離；hosted 每次乾淨、可重現。
- 機密怎麼給？→ Repository secrets＋`${{ secrets.X }}`；但 fork PR 預設拿不到 secrets、token 唯讀。

**常見誤解**

- 以為同一 workflow 的 job 會共用 workspace。
- 以為 workflow 只能在 default branch 觸發（`pull_request` 會讀 PR head branch 的 workflow）。

---

### Q53. 為什麼 `.github/workflows/ci.yml` 只在 feature branch，開 PR 也能觸發 CI？

**重點**

- `push` 事件：GitHub 先讀「被 push 的 ref」上的 workflow，再套 `on.push.branches` 過濾。push `ci/github-actions` → 讀到 workflow，但 branch ≠ `master` → **不觸發**。
- `pull_request` 事件：事件是 base `master` 上的 PR 活動，但 workflow 定義取自 **PR head branch（合併後的 merge commit）**；所以「新增 CI 的 PR」能自己驗證自己。
- PR run 的 `GITHUB_SHA` 是 `refs/pull/<N>/merge`（head 合併進 base 的測試合併）；`checkout` 預設抓這個 commit，測的是整合結果。
- Merge 進 `master` 後，`push` 事件才用 `master` 上的 workflow 跑最後一次確認。

**延伸討論**

- 想讓 feature branch push 也跑？→ `push.branches: [master, 'ci/**']`；但開 PR 後會多一個重複 run。
- `pull_request_target` 的差別？→ 在 base 分支上下文執行、可拿 secrets；**不可**拿來 checkout 或執行不受信任 PR 的程式碼。
- 怎麼擋住紅燈 merge？→ branch protection 把 CI check 設為 required，再要求 review 與禁止 force push。
- 從 Actions 頁怎麼確認？→ run 左側顯示事件（`pull_request`／`push`）與 ref（`refs/pull/N/merge`／`refs/heads/master`）。

**常見誤解**

- 「workflow 還沒 merge 到 master，所以不會跑」。
- 「push feature branch 就一定會跑 CI」→ 取決於 `branches` filter；本專案設計上靠 PR run。

---

### Q54. `setup-java` 的 `cache: maven` 快取什麼？`concurrency` 與 `permissions` 為何要設？

**重點**

- `actions/setup-java@v4`：安裝指定 `distribution`（temurin）與版本（21）；`cache: maven` 快取 `~/.m2/repository`（key 與 `pom.xml` 有關），後續 run 不必重抓依賴。
- `concurrency: { group: ci-${{ github.ref }}, cancel-in-progress: true }`：同一 ref 只留最新 run，舊的被取消；不同 branch／PR 互不影響。
- `permissions: contents: read`：`GITHUB_TOKEN` 最小權限；本 workflow 不需寫 repo、不需推 image。
- `timeout-minutes: 20`：避免卡死的測試佔用 runner（GitHub 預設 360 分鐘）。
- `-B`（batch mode）：關閉互動式進度輸出，log 乾淨、可重現。

**延伸討論**

- cache 何時失效？→ `pom.xml` 變更或 cache 到期；也可拆 `dependency:go-offline` 讓依賴層更穩。
- PR 的 `github.ref` 是什麼？→ `refs/pull/N/merge`；同 PR 新 commit 會取消舊 run；push `master` 是 `refs/heads/master`。
- 為何不用 `paths` filter 跳過文件改動？→ 成本低，且 required check 若被 skip 可能卡住 PR。

**常見誤解**

- 以為 `cache: maven` 會快取 `target/`（不會，只快取 Maven 本地倉庫）。
- 以為 `cancel-in-progress` 會取消其他 branch 的 build（只影響同 group）。

---

### Q55. 為什麼 CI 能跑 Testcontainers？需要 Docker Compose 嗎？

**重點**

- GitHub 託管 `ubuntu-latest` runner 預裝 Docker Engine；Testcontainers 直接起 `mysql:8.4`、`redis:7.4` 容器。
- **不需要 `docker compose up`**：測試用 Testcontainers 動態 port；`./mvnw -B verify` 一次跑完 59 支（含快取、給付冪等、併發）。
- 與本機差異：本機是 Windows＋Docker Desktop；CI 是 Linux 容器，換行／路徑由 `.gitattributes`（`mvnw` 強制 LF）處理。
- CI 每次都是乾淨環境，能抓出「本機殘留狀態」掩蓋的問題。

**延伸討論**

- Testcontainers 在 CI 常見失敗？→ image pull timeout、記憶體不足、Docker socket 權限；可預拉 image 或調高資源。
- 想更快？→ 把 MySQL／Redis 改成 service container 共用，但失去每測試隔離與版本一致性。
- 併發測試在 2 core runner 會 flaky 嗎？→ 本專案用 `CyclicBarrier` 卡在讀後寫前，目前穩定；仍要觀察重跑結果。

**常見誤解**

- 以為 CI 要另寫一套「只跑單元測試」的指令（本專案直接 `verify`）。
- 以為 CI 也要先 `docker compose up`。

---

### Q56. 為什麼用 `if: always()` 上傳 Surefire 報告？CI 紅了怎麼排查？

**重點**

- Step 預設「前面失敗就跳過」；`if: always()` 讓上傳在測試失敗時照跑。
- `actions/upload-artifact@v4` 上傳 `target/surefire-reports/`；`if-no-files-found: ignore` 避免沒報告時再報錯。
- 排查順序：看哪個 step 紅 → 看 log 的 `Failures: N` 與 stack → 下載 Surefire artifact 或本機重跑 `./mvnw -B -Dtest=ClassName#method test`。

**延伸討論**

- 要不要上傳 JaCoCo coverage？→ 可加，但先求 CI 穩定；coverage 門檻是下一步。
- 為何不用 `continue-on-error`？→ 那會讓 job 變綠，失去 gate 意義。
- 為何不把報告 commit 進 repo？→ 產物不進版控；artifact 有時效（預設 90 天）。

**常見誤解**

- 以為 `if: always()` 會讓失敗的 job 變成功（不會，只控制該 step 是否執行）。
- 以為只有本機能重現才叫 bug（CI 的環境差異本身就是線索）。

---

### Q57. PR 流程、branch strategy 與 code review 重點？Jenkins 對照怎麼講？

**重點**

- 本專案：`master` 保持可發布；每個變更開短命 feature branch（如 `ci/github-actions`）→ push → 開 PR → CI 綠 → merge → 刪 branch。
- PR 內容：改什麼、為什麼、怎麼驗證（指令／測試數）、風險與 rollback。
- Code review 重點：正確性（交易邊界、併發、例外）、可測試性、命名與一致性、安全（權限、輸入驗證、secrets）、文件同步（README／notes）。
- Jenkins 對照（只讀不實作）：
  - Declarative Pipeline：`pipeline { agent; stages { stage('Build') { steps { ... } } } }`
  - 憑證：`withCredentials([string(credentialsId: '...', variable: '...')])`
  - 收尾：`post { success; failure; always }`
  - rollback 不是 Jenkins 內建功能，而是「保留前版 artifact／image tag＋重新部署」的流程設計。
- GitHub Actions 用 YAML＋marketplace actions＋短期 token；Jenkins 多為自架 master／agent，外掛與維護成本較高。

**延伸討論**

- Trunk-based vs Git Flow？→ 小團隊／持續部署常用 trunk-based＋短命 branch；本專案用短命 branch＋PR 即可。
- CI 與 CD 差別？→ CI 驗證整合；CD 自動部署到環境；本專案目前只有 CI。
- 面試被問「CI 綠就代表沒 bug 嗎？」→ 只代表自動化測試通過；測試涵蓋不到的整合、資料、環境問題仍要靠 review、監控與測試補強。

**常見誤解**

- 「CI 綠就代表沒 bug」。
- 「Jenkins 負責 rollback」。

---

### 實測數據

| 項目 | 結果 |
|---|---|
| 開 PR（`ci/github-actions` → `master`） | `pull_request` run：success |
| Merge 後 push `master` | `push` run：success |
| 觸發設定 | `push` 僅 `master`；`pull_request` 僅 `master`（feature branch push 不另跑） |
| Workflow | `.github/workflows/ci.yml`；1 job、6 steps；`ubuntu-latest`、Temurin 21 |
| 測試 | `./mvnw -B verify` 59 支（Testcontainers `mysql:8.4`／`redis:7.4`） |
| 已知限制 | 無 CD／staging；無 coverage 門檻與靜態分析 |

---

## 十一、可觀測性與 JVM 排查（W3 D19）

### Q58. Micrometer、Actuator、Prometheus 三者關係？本專案怎麼接？

**重點**

- **Micrometer**：應用層 metrics facade（像 SLF4J），透過 `MeterRegistry` 收 counter／gauge／timer；Spring Boot Actuator 自動配置 JVM、HTTP、Hikari、Logback 等指標。
- 加 `io.micrometer:micrometer-registry-prometheus` → Boot 自動配置 `PrometheusMeterRegistry`，`/actuator/prometheus` 以 Prometheus text exposition format 輸出。
- `management.endpoints.web.exposure.include` 要含 `prometheus`（預設只曝露 `health`）；`/actuator/metrics` 是 JSON 查詢用，Prometheus 是給 scrape 的格式。
- `management.metrics.tags.application: ${spring.application.name}` → 所有指標帶 `application="claim-service"` label，多服務彙整時可區分。
- `management.metrics.distribution.percentiles-histogram.http.server.requests: true` → 產生 `_bucket` series，Prometheus 才能用 `histogram_quantile(0.95, ...)` 算 P95／P99；沒開只有 count／sum／max。
- 自訂 metric：`claim.cache.requests{result=hit|miss|null_hit|redis_error}` 在 Prometheus 變成 `claim_cache_requests_total{result="hit"}`（Micrometer 命名轉換：`.` → `_`、counter 加 `_total`）。
- 實測：`jvm_memory_used_bytes{area="heap",id="Eden Space"}`、`Tenured Gen`（G1 的 old gen 名稱）、`Metaspace`；`http_server_requests_seconds_count{...uri="/actuator/health/**"...} 2`。
- 自訂 counter 是**第一次有樣本才出現**：要打過會走快取的 `GET /api/v1/claims/{id}`，`claim_cache_requests_total` 才會出現在 scrape 結果。

**延伸討論**

- 為什麼不用 `/actuator/metrics` 當監控來源？→ 它是除錯查詢用的 JSON；Prometheus 要的是穩定的文字格式＋labels＋histogram。
- Label 高基數（cardinality）陷阱？→ 不可把 `claimId`／`userId` 當 label，series 會爆量；用 `uri` 樣板、`method`、`status`、`outcome`。
- Prometheus 怎麼拿資料？→ pull model，定期 scrape `/actuator/prometheus`；Grafana 查 Prometheus；告警交 Alertmanager（本專案只做應用端暴露，未架 server）。

**常見誤解**

- 「有 Micrometer 就會自動有 `/actuator/prometheus`」→ 還需要 registry 依賴＋exposure 設定。
- 「Micrometer 指標名稱跟 Prometheus 一模一樣」→ `.` 換 `_`、counter 加 `_total`。

---

### Q59. `TraceIdFilter` 怎麼設計？MDC、`OncePerRequestFilter`、log pattern 有什麼眉角？

**重點**

- **MDC**（Mapped Diagnostic Context）是 SLF4J 以 `ThreadLocal` 存的 key-value；log pattern 用 `%X{traceId:-}` 取值（沒有值時為空）。
- `OncePerRequestFilter`：同一個 request 的 forward／include 不會重複執行；`@Order(Ordered.HIGHEST_PRECEDENCE)` 最早跑，後續 filter、controller、`GlobalExceptionHandler` 的 log 都帶得到 `traceId`。
- 外部 header `X-Trace-Id` 先驗格式（`^[A-Za-z0-9_-]{8,64}$`）：防止 CRLF log injection 與超長字串；沒帶或格式不符就產生 32 碼 hex UUID。
- 回應 header 帶 `X-Trace-Id`：client 回報問題時可對照 log。
- `finally { MDC.remove(MDC_KEY); }`：Tomcat 執行緒池會重用執行緒，不清理會污染下一個 request（`MDC.clear()` 太暴力，可能清掉別人的 context）。
- log pattern：`logging.pattern.level: "%5p [traceId=%X{traceId:-}]"`。
- 實測 log：
  - `2026-12-22T21:52:43.478Z  WARN [traceId=drill-trace-0001] 1 --- [claim-service] [nio-8080-exec-5] c.e.claim.common.GlobalExceptionHandler : invalid request parameter: status=FOO`
- 容器預設時區是 UTC，log 尾端是 `Z`；要台灣時間可設 `TZ=Asia/Taipei` 或在 log pattern 指定時區。

**延伸討論**

- 微服務的分散式追蹤？→ 需要 Micrometer Tracing／OpenTelemetry，傳 W3C `traceparent`，有 `traceId`＋`spanId` 與跨服務 propagation；本專案是單體，自訂 traceId 足夠。
- `@Async`／`CompletableFuture` 會帶到 MDC 嗎？→ 不會，MDC 綁在執行緒；要用 `TaskDecorator` 複製 context。
- 為什麼不用 Spring Boot 的 `logging.pattern.correlation`？→ 那是搭配 Micrometer Tracing 時自動填 `traceId`／`spanId`；自訂 filter 用 `logging.pattern.level` 即可。

**常見誤解**

- 接受任意 `X-Trace-Id`（可被用來偽造或注入 log）。
- 以為 MDC 會自動跨執行緒。
- 只 `put` 卻忘了在 `finally` `remove`。

---

### Q60. `/actuator/metrics` 與 `/actuator/prometheus` 要看哪些指標？怎麼回答「怎麼知道服務健康」？

**重點**

- Google SRE 四個黃金訊號：**Latency、Traffic、Errors、Saturation**。
- 本專案對應：
  - Traffic：`http_server_requests_seconds_count`
  - Latency：`http_server_requests_seconds_bucket`（算 P95／P99）或 `_max`
  - Errors：`http_server_requests_seconds_count{outcome="CLIENT_ERROR"／"SERVER_ERROR"}`、`status="5xx"`
  - Saturation：`jvm_memory_used_bytes`、`jvm_gc_pause_seconds`、`hikaricp_connections_*`、`system_cpu_usage`、`process_cpu_usage`
- 自訂快取：`claim_cache_requests_total{result=...}` → hit ratio = `hit / (hit + miss + null_hit + redis_error)`。
- `/actuator/health` 與 metrics 是互補：health 是二值（UP／DOWN，給 probe 與 LB 用）；metrics 是趨勢，給告警與容量規劃。
- 實測：Eden 4.8 MB、Tenured 35 MB、Metaspace 95 MB；打兩次 `/actuator/health` 後，`uri="/actuator/health/**"` 的 counter 為 2。

**延伸討論**

- `uri` label 是實際路徑還是樣板？→ Spring MVC 用 mapping pattern（如 `/api/v1/claims/{id}`），避免高基數；404／未匹配會是 `NOT_FOUND`／`/**`。
- 正式環境為什麼要關 `show-details: always` 並限制 `/actuator/prometheus`？→ 會暴露 DB／Redis 狀態與 JVM 內部資訊；只開內網、管理埠或加認證。
- histogram 成本？→ 每個 URI×status 會多出 bucket series，cardinality 與儲存量增加；用符合 SLO 的 buckets。

**常見誤解**

- 「`/actuator/health` UP 就代表服務正常」→ 可能正在大量 500 或高延遲。
- 把 `claimId`／`userId` 當 metric label。

---

### Q61. 為什麼 runtime 容器裡沒有 `jcmd`／`jstack`？那要怎麼排查 JVM？

**重點**

- D16 的 runtime 基底 `eclipse-temurin:21-jre-jammy` 是 **JRE**，只有 `java` 等執行檔；`jcmd`／`jstack`／`jfr` 屬 JDK 工具（實測 `command -v jcmd jstack jfr` 只有 `/opt/java/openjdk/bin/java`）。
- 本次演練改在**本機 JDK 21 的 app process**：`jcmd -l` 找到 `target/claim-service-0.2.0.jar` 的 PID（同機也會列 Eclipse、lemminx、spring-boot-language-server）。
- 容器排查替代方案：
  - JDK debug image／ephemeral debug container（共享 PID namespace 與權限）
  - 臨時換成 JDK runtime（僅排查用，image 會變大）
  - Actuator `/actuator/threaddump`／`/actuator/heapdump`（須加認證）
  - 啟動時就掛 `-XX:StartFlightRecording=...` 做 JFR
- 不把 JDK 工具塞進 production JRE image：維持 image 小與攻擊面小。
- 實測：
  - `jcmd <pid> VM.version` → `OpenJDK 64-Bit Server VM version 21.0.13.1+2-LTS`
  - `jcmd <pid> VM.flags` → `-XX:+UseG1GC`、`-XX:MaxHeapSize=6362759168`（本機依宿主機記憶體估算，不是容器 limit）、`-XX:+UseCompressedOops` 等
  - `jcmd <pid> GC.heap_info` → `garbage-first heap total 221184K, used 148669K`、`Metaspace used 92254K, committed 93184K`
- 對照 D17 容器內：`mem_limit 512m`＋`MaxRAMPercentage=75` → `MaxHeapSize=402653184`（384 MiB）；容器內 JVM 才會依 cgroup 縮放。

**延伸討論**

- 為什麼 `jcmd <pid> Thread_info` 回 `Unknown diagnostic command`？→ 沒有這個命令；要用 `Thread.print`（`jstack` 的等價品）。
- `jcmd -l` 與 `jps` 差別？→ 都列 JVM process；`jcmd` 還能下診斷命令。
- 排查順序？→ 看 metrics（錯誤率／延遲／GC）→ thread dump（卡在哪）→ JFR（週期取樣）→ heap dump（懷疑洩漏才做，成本高且會 STW）。

**常見誤解**

- 以為 JRE image 內建 `jcmd`／`jstack`。
- 把 `Thread_info` 當成指令。
- 在 production 隨意 `GC.heap_dump`（檔案巨大且會 stop-the-world）。

---

### Q62. `jcmd Thread.print`、`jstack`、JFR 怎麼用？怎麼看？

**重點**

- `jstack -l <pid>` ≈ `jcmd <pid> Thread.print -l`：列出每個執行緒狀態（`RUNNABLE`／`WAITING`／`TIMED_WAITING`／`BLOCKED`）、stack、locked synchronizers，並自動偵測 deadlock。
- 實測 `Thread.print`：31 個執行緒；`Reference Handler`（`RUNNABLE`，等 native pending list）、`Finalizer`（`WAITING (on object monitor)`）、`Signal Dispatcher`／`Attach Listener`（`RUNNABLE`）；加 `-l` 後每個執行緒多出 `Locked ownable synchronizers: - None`。
- 常見判讀：
  - `WAITING (parking)` 停在 `ThreadPoolExecutor.getTask` → 閒置 worker
  - `BLOCKED` 等 monitor → 鎖競爭
  - `RUNNABLE` 停在 `socketRead`／`socketAccept` → 等 IO（正常）
  - 大量執行緒停在同一段 business code → 效能瓶頸線索
- `GC.heap_info`：G1 的 total／used、young／survivor region 數、Metaspace 使用量；要看物件直方圖用 `GC.class_histogram`（會 STW）。
- **JFR**（JDK Flight Recorder）：`jcmd <pid> JFR.start name=drill duration=30s filename=drill.jfr settings=profile` → 30 秒後自動停止並寫檔；`JFR.check` 查錄製狀態；可用 JDK Mission Control 開 `.jfr`。
- 實測：`drill.jfr` 368,229 bytes；執行 `JFR.check` 時 recording 已因 duration 到期自動結束，因此回 `No available recordings.`（檔案已寫出，不是失敗）。
- JFR 是 event-based、低 overhead（`profile` 約幾 %），適合 production 短時間取樣。

**延伸討論**

- 想中途抓檔案？→ `jcmd <pid> JFR.dump name=drill filename=...`，或 `JFR.stop`。
- 怎麼讓 JFR 在啟動就開？→ `-XX:StartFlightRecording=filename=...,settings=profile,duration=60s`（可放 `JAVA_TOOL_OPTIONS`）。
- Thread dump 要看什麼？→ BLOCKED 的鎖鏈、長時間 RUNNABLE 的 stack、Tomcat `http-nio-*` 是否滿、deadlock 區塊。
- 為什麼本次容器內不能用 JFR？→ 同 Q61，JRE image 沒有 `jfr`／`jcmd`。

**常見誤解**

- 把 `.jfr`／thread dump 檔 commit 進 repo（含環境資訊且體積大；本次 `drill.jfr` 誤入 commit，已移除並加 `.gitignore`）。
- `JFR.check` 沒看到 recording 就以為 JFR 失敗（也可能只是已結束）。

---

### Q63. 面試怎麼用 60–90 秒講「可觀測性＋一次 JVM 排查」？

**重點**

- 用 STAR 骨架：
  - 情境：單體理賠服務需要回答「服務健康嗎？慢在哪？哪個請求出事？」
  - 行動：加 Prometheus registry＋histogram＋application tag；自訂 `TraceIdFilter` 把 `X-Trace-Id`／UUID 放進 MDC 與回應 header；用 `jcmd`／JFR 做 30 分鐘排查演練
  - 結果：`/actuator/prometheus` 有 JVM／HTTP／cache 指標；400 回應與 log 可用 `drill-trace-0001` 對上；取得 `VM.flags`、`GC.heap_info`、`drill.jfr`（368 KB）
- 一定要講取捨：
  - 自訂 traceId 而非 Micrometer Tracing：單體夠用、零額外依賴；多服務要 W3C `traceparent`＋spanId。
  - JRE image 不放 JDK 工具：image 小、攻擊面小；排查靠本機 JDK／debug container／Actuator。
  - histogram 打開會增加 series 數，但才能算 P95／P99。

**延伸討論**

- 被問「為什麼不用 OpenTelemetry」→ 範圍控制；先把 metrics／log／traceId 最小閉環做好，微服務再上自動 instrumentation、sampling、exporter。
- 被問「告警怎麼設」→ 依 SLO：P95 延遲、5xx 比例、GC pause、heap after GC、Hikari pending threads；用 burn rate 避免吵鬧。
- 被問「log 怎麼集中」→ 結構化 JSON log＋集中式系統（ELK／Loki）＋traceId 串連；本專案目前是文字 log＋traceId。

**常見誤解**

- 只背工具名（Prometheus、Grafana、JFR），講不出指標名稱、取捨與實測數據。

---

### 實測數據

| 項目 | 結果 |
|---|---|
| Prometheus | `/actuator/prometheus` 可讀；`jvm_memory_used_bytes`（Eden 4.8 MB、Tenured 35 MB、Metaspace 95 MB）、`http_server_requests_seconds_count{uri="/actuator/health/**"} 2` |
| traceId | `curl -H "X-Trace-Id: drill-trace-0001"` → 回應 header 同值；log 出現 `WARN [traceId=drill-trace-0001] ... invalid request parameter: status=FOO` |
| 測試 | `./mvnw -B verify` 63 支全綠（新增 `TraceIdFilterTest` 4 支） |
| `jcmd -l` | 找到 PID 20304（`target/claim-service-0.2.0.jar`） |
| `VM.version` | OpenJDK 64-Bit Server VM 21.0.13.1+2-LTS |
| `VM.flags` | `-XX:+UseG1GC`、`-XX:MaxHeapSize=6362759168`（本機）、`-XX:+UseCompressedOops` |
| `GC.heap_info` | G1 heap total 221,184K／used 148,669K；Metaspace used 92,254K |
| `Thread.print` | 31 個執行緒；Reference Handler／Finalizer／Signal Dispatcher／Attach Listener；`-l` 多 `Locked ownable synchronizers: - None`（`threaddump*.txt` 已 gitignore） |
| JFR | `JFR.start name=drill duration=30s settings=profile` → `drill.jfr` 368,229 bytes；`JFR.check` 於結束後回 `No available recordings.` |
| 容器限制 | `eclipse-temurin:21-jre-jammy` 只有 `java`，無 `jcmd`／`jstack`／`jfr`；演練於本機 JDK process |
| 踩坑 | `jcmd <pid> Thread_info` → `Unknown diagnostic command`（應用 `Thread.print`）；`drill.jfr` 誤入 commit，已移除並加 `.gitignore` |

---

## 十二、效能實測總表

| 實驗 | 寫法 | 讀取列數 | 時間 | 結論 |
|---|---|---|---|---|
| 複合索引前（5 萬筆） | `WHERE status=? ORDER BY created_at DESC LIMIT 20` | 50,000 + filesort | 129 ms | 全表掃描加排序 |
| 複合索引後（5 萬筆） | 同上 + `(status, created_at)` | 20（回表） | 3.49 ms | 約 37 倍、無 filesort |
| offset 深分頁（1 萬筆） | `LIMIT 20 OFFSET 9900` | 9,920 + 排序 | 7.3 ms | 成本 O(offset) |
| 強制 index | 同上 + `FORCE INDEX (created_at)` | 9,920（回表） | 31.6 ms | 比全表更慢 |
| keyset | `created_at < ? OR (= ? AND id < ?)` | 20 | 0.13 ms | 約 57 倍 |
| 函式包欄位 | `DATE(created_at) = 昨天` | 10,000 | 6.55 ms | non-sargable |
| 範圍條件 | `created_at >= 昨天 AND < 今天` | 0 | 0.01 ms | sargable |
| 無索引 | `policy_no = ?` | 10,000 | 3.84 ms | 全表掃描 |
| 有索引 | 同上 + index | 20 | 0.07 ms | 約 55 倍（量完即刪） |
| 複合索引深頁 | `status=? ORDER BY ... OFFSET 1900` | 1,920 | 8.32 ms | 無 filesort，offset 仍貴 |

---

## 十三、實作踩坑速查

| 症狀 | 原因 | 解法 |
|---|---|---|
| `curl -d '{"claimantName":"王小明"}'` → `Invalid UTF-8 start byte 0xa4` | `curl.exe` 是原生程式，命令列參數被轉成 ANSI（CP950） | 用 UTF-8 檔 + `--data-binary @file` |
| mysql CLI 中文顯示亂碼、條件查不到但不報錯 | client 字集 fallback 成 `latin1` | `--default-character-set=utf8mb4` |
| 想確認中文欄位內容與長度 | `HEX()` 只看 bytes | 用 `LENGTH()` + `CHAR_LENGTH()`（中文 3 bytes × 字數） |
| `ddl-auto=validate` 沒抓到 `DECIMAL(15,2)` 改 `(12,2)` | Hibernate 不驗 precision／scale／unique／index | 另寫 repository 測試（unique、scale） |
| `saveAndFlush` 後 `findById` 拿到舊值（12345.678） | 同交易命中一級快取，沒發 SELECT | `entityManager.clear()` 後重查；把 `setScale` 放進建構子 |
| 找不到 `com.fasterxml.jackson.databind` | Boot 4 預設 Jackson 3 | 改用 `tools.jackson.databind`；例外接 `JacksonException` |
| 快取失效行為在測試中沒有發生 | 測試方法加了 `@Transactional`，交易不會 commit；且 Redis 不隨測試交易回滾 | 失效測試不加 `@Transactional`；`@BeforeEach` 清 `claim:v1:*` |
| 併發測試有時多於 1 個成功 | 只同步起跑，晚讀到的執行緒看到已進版 | `CyclicBarrier` 卡在 `findById` 之後、寫入之前；測試不加 `@Transactional` |
| `FORCE INDEX` 讓深分頁變慢 | 9,920 次隨機回表比順序掃表 + 排序貴 | 接受優化器選擇；用 keyset 解決深分頁 |
| keyset 查詢回 0 列 | cursor 取錯（比最舊資料還舊或與排序不符） | cursor 從同一份 `ORDER BY` 的邊界列整組取得 |
| 第一次回應 `paidAt` 有 8 位小數、重放變 6 位小數 | Windows `LocalDateTime.now()` 精度到 100ns；MySQL `DATETIME(6)` 只存微秒並四捨五入 | 寫入前 `truncatedTo(ChronoUnit.MICROS)`（`Claim`、`ClaimAudit`、`ClaimPayout` 一併處理） |
| `pool.submit(() -> { start.await(); ... })` 編譯錯誤 `Unhandled exception type InterruptedException` | 無回傳值的 lambda 目標是 `Runnable`，`run()` 不能拋 checked exception | lambda 內 try/catch `InterruptedException` 並 `Thread.currentThread().interrupt()`；或改成有回傳值的 `Callable` |
| 給付冪等測試若加 `@Transactional`，撞 unique 後重查贏家失敗 | 交易被標 rollback-only，例外後無法在同一交易繼續 | 測試不加 `@Transactional`；service 用 `TransactionTemplate` 切交易、例外在交易外 catch |
| 第一次 `docker build` 超過 10 分鐘，像卡住 | 下載 base image（Maven 246s、JRE 112s）＋`dependency:go-offline`（510s） | 屬正常；第二次只改 `src` 時依賴層命中，`package` 5.8s |
| `docker exec claim-app cat /sys/fs/cgroup/memory.max` 變成 `C:/Program Files/Git/...` | Git Bash（MSYS2）把以 `/` 開頭的參數轉成 Windows 路徑 | `docker exec claim-app sh -c 'cat /sys/fs/cgroup/memory.max'`，或 `MSYS_NO_PATHCONV=1`，或路徑前加 `//` |
| workflow 只在 feature branch，PR 卻觸發 CI | `pull_request` 事件從 PR head branch 讀 workflow；`push` 則讀被 push 的 ref 再套 branch filter | 屬正常；`master` 的 push run 在 merge 後才跑（見 Q53） |
| push feature branch 沒跑 CI | `on.push.branches: [master]` 把其他 branch 濾掉 | 設計如此，靠 PR run；要直接跑就加 branch pattern |
| CI 上 `./mvnw` 出現 Permission denied | repo 內 `mvnw` 的 git mode 是 100644 | `git update-index --chmod=+x mvnw`＋workflow 加 `chmod +x mvnw` |
| 重灌後 `git status` 報 dubious ownership | 新機 SID 與舊機不同，owner 不符 | `git config --global --add safe.directory D:/opencode/claim-service` |
| `/actuator/prometheus` 回 404 | 缺 `micrometer-registry-prometheus` 依賴，或 exposure 沒含 `prometheus` | 加依賴並設 `management.endpoints.web.exposure.include: health,info,metrics,prometheus` |
| Prometheus scrape 不到 `claim_cache_requests_total` | 自訂 counter 尚未有樣本（還沒打過 `GET /api/v1/claims/{id}`）；或命名轉換看錯 | 先打一次會走快取的請求；Micrometer `.` → Prometheus `_`、counter 加 `_total` |
| log 沒有 `[traceId=...]` | pattern 沒設或 filter 順序太晚；MDC 不跨執行緒 | `logging.pattern.level: "%5p [traceId=%X{traceId:-}]"`；filter 用 `HIGHEST_PRECEDENCE`；async 要手動傳 context |
| `jcmd <pid> Thread_info` → `Unknown diagnostic command` | 沒有這個命令 | 用 `jcmd <pid> Thread.print`（等同 `jstack <pid>`）；`jcmd <pid> help` 查全部 |
| `JFR.check` 回 `No available recordings.` | `duration=30s` 已到，recording 自動結束並寫檔 | 直接看 `drill.jfr`；要中途抓用 `JFR.dump` |
| Git Bash `bash: $null: ambiguous redirect` | 把 PowerShell 的 `$null` 打進 Git Bash，被當成檔名 | Git Bash 用 `> /dev/null` |
| 容器內 `jcmd: not found` | runtime 是 `eclipse-temurin:21-jre-jammy`（JRE 無 JDK 工具） | 本機 JDK process 演練，或用 JDK debug image／ephemeral container／Actuator threaddump |
| `drill.jfr`／dump 檔被 commit 進 repo | `git add .` 前沒看 `git status` | `.gitignore` 加 `*.jfr`、`*.hprof`、`threaddump*.txt`；已 commit 用 `git rm --cached` 加後續 commit 移除 |

---

## 十四、專案位置速查

- API、錯誤碼、快取設計、Docker 與已知限制：見根目錄 [`README.md`](../README.md)。
- 資料庫 migration：`src/main/resources/db/migration/`（V1–V6）。
- 核心程式：`src/main/java/com/example/claim/`（`claim`、`payout`、`cache`、`audit`、`common`）；測試：`src/test/java/com/example/claim/`。
- 容器：`Dockerfile`（multi-stage）、`.dockerignore`、`docker-compose.yml`（app＋MySQL＋Redis、healthcheck、probes）。
- CI：`.github/workflows/ci.yml`（`push`／`pull_request` 限 `master`、JDK 21、Maven cache、上傳 Surefire 報告）。
- 觀測：`common/TraceIdFilter.java`（`X-Trace-Id`／MDC）、`application.yml` 的 `management`（metrics／prometheus／histogram）與 `logging.pattern.level`；`docs/notes.md` 第十一節。
