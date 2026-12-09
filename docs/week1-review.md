# Week 1 回顧（2026-12-03 ～ 12-09）

## 1. 完成清單

| 日 | 主題 | 產出 | commit |
|---|---|---|---|
| D1 | 環境、專案骨架 | 可建置專案、first commit、GitHub 推送 | `c62b8bf` |
| D2 | Docker、health | MySQL 8.4 + Redis 7.4、`application.yml`、health UP | `3cf0b2c` |
| D3 | 第一個 API | `Claim` entity、Flyway V1、POST/GET、統一錯誤格式 | `5efd8e3` |
| D4 | Testcontainers | 不依賴本機 DB 的整合測試（9 支） | `c553403` |
| D5 | DTO、交易邊界 | `ClaimResponse`、`ClaimMapper`、`ClaimServiceTest`（12 支） | `24ba0ef` |
| D6 | 分頁、索引 | `GET /claims?status=&page=&size=`、V2 索引、EXPLAIN 筆記（16 支） | `f3bd10a` |
| D7 | README、review | `README.md`、`docs/*`、`v0.1.0` | 本次 |

## 2. 實際投入

| 日 | 計畫 | 實際 | 備註 |
|---|---|---|---|
| 12/03（四） | 2h | 3h | |
| 12/04（五） | 2h | 3h | |
| 12/05（六） | 5h | 4h | |
| 12/06（日） | 5h | 4h | |
| 12/07（一） | 2h | 3h | |
| 12/08（二） | 2h | 3h | |
| **合計** | 18h | **19h** | 目標區間 16–20h |

> 若合計低於 16h，優先砍「筆記整理」而不是「寫程式與測試」。

## 3. 卡點與解法（本週最有價值的四個）

### 3.1 中文送不進 API：`Invalid UTF-8 start byte 0xa4`

- **現象**：`curl -d '{"claimantName":"王小明"}'` → 500，Jackson 說 byte `0xa4` 不是合法 UTF-8
- **原因**：`curl.exe` 是原生 Windows 程式，命令列參數被 CRT 轉成 ANSI（CP950/Big5）；
  Git Bash 本身是 UTF-8，但傳給原生程式時被轉了一次
- **解法**：request body 存成 UTF-8 檔 + `--data-binary @http/create-claim.json`
- **順手修**：`HttpMessageNotReadableException` 原本落到 500 → 改回 400 `INVALID_REQUEST`
- **學到**：4xx / 5xx 的分界是「誰的錯」；每個修過的 bug 都要有測試鎖住

### 3.2 `ddl-auto=validate` 擋不住 precision 錯誤

- **現象**：把 `DECIMAL(15,2)` 改成 `(12,2)`，測試照樣全綠
- **原因**：Hibernate 只比對「欄位存在」與「JDBC 型別」，**不驗 precision / scale / unique / index**
- **補救**：另寫 `ClaimRepositoryTest`，用重複 `claim_no` 驗 unique key
- **學到**：工具會給你「假的安全感」；要知道每個檢查的守備範圍

### 3.3 `saveAndFlush` 後 `findById` 拿到舊值（12345.678）

- **現象**：DB 是 `DECIMAL(15,2)`，但重查後金額還是三位小數
- **原因**：同交易內 `findById` 命中**一級快取**，根本不發 SELECT
- **驗證**：`entityManager.clear()` 後重查才看到 `12345.68`
- **修正**：把 `setScale(2, HALF_UP)` 移進 `Claim` 建構子 → 記憶體與 DB 一致
- **學到**：flush ≠ 重新讀取；「重建議」與「DB 值」可能是兩個世界

### 3.4 中文查詢條件靜默查不到

- **現象**：`WHERE claimant_name = '王小明'` 回 0 筆，加 `--default-character-set=utf8mb4` 後有 4 筆
- **診斷**：`HEX()` 兩邊相同（bytes 沒壞）→ 差別在 `CHAR_LENGTH`：`latin1` 是 9、`utf8mb4` 是 3
- **原因**：container 沒有 `LANG`，client 字集 fallback 成 `latin1`；比對時字面量被轉成欄位字集，變成亂碼字串
- **學到**：`HEX` 只看 bytes，看不出字集標籤；驗證要用 `LENGTH` + `CHAR_LENGTH`

## 4. 技術債清單

| # | 項目 | 影響 | 預計處理 |
|---|---|---|---|
| 1 | `status` 無狀態機，可任意改 | 業務正確性 | W2 D8 |
| 2 | 無樂觀鎖 / 版本欄位 | 併發 lost update | W2 D8–D9 |
| 3 | 派案無併發控制 | 同一案件可能被多人處理 | W2 D9 |
| 4 | 無稽核紀錄 | 無法追溯誰改了什麼 | W2 D10 |
| 5 | `claimNo` 用 UUID | 不可排序、無業務語意 | W3 D15 |
| 6 | Redis 已配置但未使用 | 未發揮快取效果 | W2 D11–D12 |
| 7 | 無 Dockerfile、無 CI | 無法自動化交付 | W3 D16–D18 |
| 8 | 無 OpenAPI 文件 | 前端與測試難協作 | W3 D19 |
| 9 | `health` 暴露 db/redis 細節 | 資訊暴露 | W4 D22 |
| 10 | `docker-compose.yml` 密碼寫死 | 練習可接受 | W4 |

## 5. 技術重點自測（10 題）

看 `docs/tech-notes-w1.md`，不看筆記講 60–90 秒：

- [ ] Q1 Java 8→21
- [ ] Q2 HashMap
- [ ] Q3 IoC / Bean 生命週期
- [ ] Q4 自動配置
- [ ] Q5 REST 設計
- [ ] Q6 Validation / 例外
- [ ] Q7 `@Transactional`
- [ ] Q8 測試分層
- [ ] Q9 索引
- [ ] Q10 分頁

**標準**：至少 7 題能完整說明且沒有常見誤解。

## 6. W2 預告（12/10–12/16）

| 日 | 主題 |
|---|---|
| D8 | `ClaimStatus` 狀態機 + 樂觀鎖 |
| D9 | 派案併發（`SELECT ... FOR UPDATE` vs 樂觀鎖） |
| D10 | 稽核紀錄與 rollback（`REQUIRES_NEW`） |
| D11 | Redis 快取（cache-aside） |
| D12 | 快取失效與一致性 |
| D13 | 慢 SQL 排查 |
| D14 | W2 review |

## 7. 一句話總結

> 「這週最大的收穫不是把 API 寫出來，而是學會**用 bytes 和執行計畫驗證自己的假設**——
> 亂碼事件證明『顯示正確 ≠ 資料正確』，EXPLAIN 證明『加了索引 ≠ 變快』。」
