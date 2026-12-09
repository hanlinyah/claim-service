# Week 1 技術重點（claim-service）

> 用法：每題先不看筆記、用自己的話講 60–90 秒，再對照「關鍵字」。講不出來的做記號，隔天再講一次。
> 標準：10 題能完整說明 7 題以上 → W1 重點已掌握。

---

## Q1. Java 8 到 21，你實際用過哪些新特性？

**60 秒版**

- `record`：不可變資料載體，自動產生 `equals/hashCode/toString`；本專案用它做 `ApiResponse`、`CreateClaimRequest`、`ClaimResponse`、`PageResponse`
- `var`：**只能用在區域變數**，編譯期推斷型別，不影響執行期
- `sealed interface` + `permits`：限制實作類型，適合「有限的狀態／結果種類」
- pattern matching（`instanceof` 與 `switch`）：少寫轉型與 `if` 鏈
- text block `"""`：JSON、SQL 多行字串；測試裡的 request body 就是這樣寫的
- `Optional`、`Stream`：Java 8 就有，重點是不要拿 `Optional` 當欄位型別
- virtual threads（Java 21 正式）：用**阻塞式寫法**就能有高吞吐；**不要池化**，也不要用在 CPU-bound

**追問**

- record 可以繼承嗎？→ 不行，隱含 `final`，但可以實作 interface
- record 適合當 JPA entity 嗎？→ 不適合：需要 no-arg constructor、可變狀態、代理
- virtual thread 會不會讓 synchronized 出事？→ 會 pin 住 carrier thread（Java 21 的已知限制），IO 阻塞建議用 `ReentrantLock`

**地雷**

- 說「virtual thread 一定比平台執行緒快」
- 說「var 是動態型別」（它是靜態強型別，只是省略宣告）

---

## Q2. HashMap 的實作原理？為什麼容量是 2 的次方？

**60 秒版**

- 結構：`Node[] table` + 鏈結串列；單一 bucket 超過 **8** 個且容量 ≥ **64** 時轉紅黑樹
- 定位：`hash = h ^ (h >>> 16)`（高位參與運算）、`index = (n - 1) & hash`
- 容量 2 的次方：讓 `(n-1) & hash` 等價於取餘數，且位元運算快
- 負載因子 0.75：空間與碰撞的折衷；超過就 `resize` 成兩倍，重新分配
- Java 8 之後尾插法（避免舊版頭插法在併發下成環）

**追問**

- `equals` 回 true 時 `hashCode` 一定要相同嗎？→ 是，合約；反之不要求
- 為什麼用可變物件當 key 很危險？→ `hashCode` 變了，就找不到原本的 bucket
- HashMap 執行緒安全嗎？→ 不安全；併發用 `ConcurrentHashMap`（分段 CAS + synchronized 單 bucket）

**地雷**

- 說「HashMap 執行緒安全」
- 說「鏈結長度到 8 就一定轉紅黑樹」（還要容量 ≥ 64，否則先 resize）

---

## Q3. IoC / DI 與 Bean 生命週期？

**60 秒版**

- IoC：物件建立與相依關係交給容器；DI 是實現手段
- 三種注入：建構子（推薦）、setter、欄位（不推薦，難測試、可能 null）
- 生命週期：`BeanDefinition` 載入 → 實例化 → 屬性填充 → `Aware` 回呼 → `BeanPostProcessor#before` → `@PostConstruct`／`afterPropertiesSet`／`init-method` → `BeanPostProcessor#after`（**AOP 代理在這一步產生**）→ 使用 → `@PreDestroy`
- 本專案全部用建構子注入，所以 `ClaimServiceTest` 可以不啟動 Spring 直接 `new`

**追問**

- 循環依賴怎麼解？→ 三級快取（singletonObjects / earlySingletonObjects / singletonFactories），**只對 setter／欄位注入有效**；建構子注入無法解，會直接報錯
- `@PostConstruct` 裡可以呼叫其他 bean 嗎？→ 可以，但交易代理可能還沒完全套用；需要交易請用 `ApplicationRunner` 或事件
- prototype bean 誰負責銷毀？→ 容器不管，呼叫端自己處理

**地雷**

- 說「建構子注入也能解循環依賴」
- 說「BeanPostProcessor 在初始化之後才執行」（before 在初始化前）

---

## Q4. Spring Boot 自動配置怎麼運作？

**60 秒版**

- `@SpringBootApplication` = `@SpringBootConfiguration` + `@EnableAutoConfiguration` + `@ComponentScan`
- `@EnableAutoConfiguration` 會載入 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 列出的配置類
- 每個自動配置都掛條件：`@ConditionalOnClass`、`@ConditionalOnMissingBean`、`@ConditionalOnProperty`
- 「使用者自訂優先」：你定義了 `DataSource`，自動配置就退讓
- `starter` 只是「一組相依 + 對應的自動配置」

**追問**

- 怎麼看哪些自動配置生效？→ `--debug` 或 `/actuator/conditions`
- 怎麼排除某個自動配置？→ `@SpringBootApplication(exclude = ...)` 或 `spring.autoconfigure.exclude`
- 為什麼 `application.yml` 能覆蓋預設？→ 外部化配置的優先順序（命令列 > 環境變數 > profile yml > application.yml > 預設值）

**地雷**

- 說「自動配置是掃描 classpath 後自動 new 物件」（少了條件判斷與退讓機制）

---

## Q5. REST API 你會怎麼設計？

**60 秒版**

- 資源導向：`/api/v1/claims`、`/api/v1/claims/{id}`；動詞交給 HTTP method
- `POST` 建立 → **201 + `Location` header**；`GET` 查詢 → 200；`DELETE` → 204
- `PUT` 全量取代、`PATCH` 部分更新；`PUT` / `DELETE` 應具 **idempotency**
- 錯誤也要有結構：本專案統一 `{code, message, data}`，並用 `code` 表達業務語意
- 版本化：路徑 `/v1`，最簡單也最常見

**追問**

- `POST` 重複送會建兩筆怎麼辦？→ idempotency key（Week 3 的冪等給付就是這個主題）
- 為什麼不把 entity 直接回傳？→ 洩漏內部欄位、lazy 序列化、schema 變更等於 API 破壞性變更
- 400 和 409 怎麼分？→ 400 是格式／驗證錯誤；409 是狀態衝突（重複、版本不合）

**地雷**

- `POST` 回 200
- 用 GET 做「改變狀態」的操作

---

## Q6. Validation 與全域例外處理怎麼做？

**60 秒版**

- 在**邊界**驗證：`@Valid @RequestBody`，DTO 上用 `@NotBlank`、`@NotNull`、`@DecimalMin`、`@Digits`
- 失敗丟 `MethodArgumentNotValidException` → `@RestControllerAdvice` 統一轉 400
- 業務例外（`ClaimNotFoundException`）→ 404；資料衝突 → 409
- **4xx 是請求方的錯，5xx 是伺服器的錯**：JSON 格式錯誤也曾被我錯放到 500，已修正為 `INVALID_REQUEST` 400
- 保底 `Exception` handler 只回通用訊息，**完整 stack trace 只進 log**（避免洩漏內部結構與個資）

**追問**

- `@ControllerAdvice` 怎麼挑 handler？→ 最具體的例外型別優先
- 驗證訊息怎麼在地化？→ `messages.properties` + `MessageSource`
- 為什麼要 `@Digits(fraction = 2)`？→ 金額只接受兩位小數，錯在入口就擋掉

**地雷**

- 把格式錯誤回 500（會讓監控誤報、前端誤以為可重試）
- 把 exception message 原樣回給前端

---

## Q7. `@Transactional` 的行為與陷阱？

**60 秒版**

- 原理：Spring AOP 代理在方法前後開／提交交易；**自我呼叫（`this.xxx()`）不經過代理 → 失效**
- 傳播：`REQUIRED`（預設，加入或新開）、`REQUIRES_NEW`（新連線、外層 suspend，例：稽核紀錄）
- rollback：預設只對 `RuntimeException` / `Error`；checked exception 要 `rollbackFor`
- `readOnly = true`：關閉 dirty checking、可走唯讀連線
- 交易內**不要**呼叫外部 API／寄信，會拉長連線與鎖的持有時間
- `private`、`final` 方法加 `@Transactional` 無效

**追問**

- 交易 rollback 後 catch 例外繼續用會怎樣？→ 交易已 mark rollback-only，commit 時拋 `UnexpectedRollbackException`
- 交易邊界該畫在哪？→ Service 的 public 業務方法；Controller 不開
- 為什麼 `open-in-view=false` 要搭配 DTO？→ 交易結束 entity 就 detached，lazy 關聯在序列化時會爆

**地雷**

- 說「加在 private 方法上也有效」
- 說「checked exception 也會自動 rollback」

---

## Q8. 單元測試、切片測試、整合測試怎麼分工？

**60 秒版**

- **unit**：只測一個類別，協作者 mock；毫秒級。本專案 `ClaimServiceTest` 用建構子注入 + Mockito，不啟動 Spring
- **slice**：只載入一層，如 `@WebMvcTest`（MVC）、`@DataJpaTest`（JPA）
- **integration**：`@SpringBootTest` + 真外部服務；本專案用 **Testcontainers 起真 MySQL**，Flyway 每次重建 schema
- 為什麼不用 H2？→ 方言、collation、鎖、隔離級別都不同，會出現「H2 綠、MySQL 紅」
- 測試隔離：`@Transactional` 讓每個測試 rollback（**`RANDOM_PORT` 無效**，因為不同執行緒／連線）

**追問**

- `ddl-auto=validate` 驗什麼？→ 表／欄位存在與 JDBC 型別；**不驗 precision、unique、index**
- 所以約束怎麼測？→ 另外寫 repository 測試，例如重複 `claim_no` 必須拋 `DataIntegrityViolationException`
- `saveAndFlush` 後 `findById` 為什麼拿到舊值？→ 一級快取命中；要看 DB 真值需 `entityManager.clear()`

**地雷**

- 說「H2 跟 MySQL 行為一樣」
- 說「有 integration test 就不用 unit test」（回饋太慢）

---

## Q9. 索引怎麼設計？什麼情況用不到？

**60 秒版**

- InnoDB 用 **B+ tree**：非葉節點只存 key、葉節點以鏈結串列相連 → 樹矮、範圍掃描快
- 主鍵是**聚簇索引**（資料在葉節點）；二級索引葉節點存主鍵 → 查非索引欄位要**回表**
- **覆蓋索引**：查詢欄位全在索引內 → `Using index`，不回表
- **最左前綴**：`(status, created_at)` 沒有 `status` 條件時，`created_at` 無法單獨用來過濾／排序
- 用不到索引：`LIKE '%abc'`、欄位加函式（`WHERE DATE(created_at)=...`）、型別不一致、選擇性太低
- `Using filesort` 代表無法用索引順序滿足 `ORDER BY`

**追問**

- 索引越多越好嗎？→ 不是：每個 INSERT 要維護 B+ tree、佔磁碟與 buffer pool、優化器更難選
- 怎麼確認索引有效？→ `EXPLAIN`（`type`、`key`、`key_len`、`Extra`）+ `EXPLAIN ANALYZE` 看實際耗時；本專案 129ms → 3.49ms
- ASC 索引能服務 `ORDER BY ... DESC` 嗎？→ 可以，`Backward index scan`；混合方向才需要降序索引

**地雷**

- 說「索引一定讓查詢變快」（小表、低選擇性、回表成本都可能讓它變慢）
- 說「`type=index` 就是全表掃描」

---

## Q10. 分頁怎麼做？深分頁有什麼問題？

**60 秒版**

- `LIMIT offset, size`：MySQL 仍要**掃過並丟棄**前 `offset` 列，成本隨頁碼線性上升
- 深分頁解法：**keyset pagination**（`WHERE (created_at, id) < (?, ?)`），效能穩定、但不能跳頁
- `COUNT(*)` 也是成本：Spring Data 的 `Page` 會多發一條 count；可用 `Slice`（只回 `hasNext`）、快取總數、或改「載入更多」
- 排序一定要有 **tie-breaker**（例如 `id`），否則同時間的資料在翻頁時可能重複或遺漏
- 本專案：`page` 0-based、`size` 上限 100、排序 `createdAt DESC, id DESC`

**追問**

- 為什麼不直接把 `Page` 序列化回前端？→ `PageImpl` 的 JSON 結構不穩定，且暴露 `pageable`、`sort` 等內部欄位
- offset 分頁 vs keyset 分頁怎麼選？→ 後台表格需要跳頁 → offset；無限滾動／時間軸 → keyset
- 為什麼 `size` 要設上限？→ 防止 `size=1000000` 造成 DB 與記憶體壓力

**地雷**

- 說「`LIMIT 100000, 20` 只掃 20 列」
- 分頁排序只用 `created_at`（沒有唯一鍵 tie-breaker）
