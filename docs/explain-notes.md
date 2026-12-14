# EXPLAIN 筆記：claim 分頁查詢的索引設計

> 目的：用實測證明「為什麼要建這兩個索引」，以及怎麼讀 `EXPLAIN`。
> 環境：MySQL 8.4（Docker）、Spring Boot 4.2、5 萬筆 `claim`。

## 1. 資料集

```sql
SET SESSION cte_max_recursion_depth = 100000;
INSERT INTO claim (claim_no, policy_no, claimant_name, claim_amount, status, created_at, updated_at)
WITH RECURSIVE seq(n) AS (
    SELECT 1
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 50000
)
SELECT CONCAT('SEED', LPAD(n, 10, '0')),
       CONCAT('POL', LPAD(n, 8, '0')),
       '測試客戶',
       1000.00 + n,
       ELT(1 + MOD(n, 5), 'SUBMITTED', 'UNDER_REVIEW', 'APPROVED', 'REJECTED', 'PAID'),
       NOW() - INTERVAL n MINUTE,
       NOW()
FROM seq;
```

```sql
SELECT status, COUNT(*) FROM claim GROUP BY status;   -- 各約 10000 筆
SELECT COUNT(*) FROM claim;                           -- 50000
```

索引現況（`SHOW INDEX FROM claim`）：

| Key | 欄位 | Cardinality |
|---|---|---|
| `PRIMARY` | `id` | 49878 |
| `uk_claim_claim_no` | `claim_no` | 49372 |
| `idx_claim_status_created_at` | `status`, `created_at` | 4 / 49081 |
| `idx_claim_created_at` | `created_at` | 48558 |

---

## 2. 查詢 A：`WHERE status = ? ORDER BY created_at DESC LIMIT 20`

```sql
EXPLAIN SELECT id, claim_no, claimant_name, claim_amount, status, created_at, updated_at
FROM claim
WHERE status = 'SUBMITTED'
ORDER BY created_at DESC
LIMIT 20;
```

### 加索引前（只有 PK 與 `uk_claim_claim_no`）

| 欄位 | 值 |
|---|---|
| `type` | `ALL` |
| `possible_keys` | `NULL` |
| `key` | `NULL` |
| `rows` | 49878 |
| `filtered` | 10.0 |
| `Extra` | `Using where; Using filesort` |

`EXPLAIN ANALYZE`：

```
-> Limit: 20 row(s)  (cost=5076 rows=20) (actual time=129..129 rows=20 loops=1)
    -> Sort: claim.created_at DESC, limit input to 20 row(s) per chunk  (actual time=129..129 rows=20)
        -> Filter: (claim.status = 'SUBMITTED')  (actual time=2.63..117 rows=10000 loops=1)
            -> Table scan on claim  (actual time=2.5..112 rows=50000 loops=1)
```

解讀：

- 全表掃描 5 萬列 → 過濾出 1 萬列 → **全部排序**後取 20 列
- 最貴的是 `Sort`（filesort），因為資料量大又無法用索引順序
- `filtered=10.0` 是優化器「猜」只有 10% 符合，實際是 20%（1 萬/5 萬）

### 加索引後（`idx_claim_status_created_at (status, created_at)`）

| 欄位 | 值 |
|---|---|
| `type` | `ref` |
| `possible_keys` | `idx_claim_status_created_at` |
| `key` | `idx_claim_status_created_at` |
| `key_len` | **82** |
| `ref` | `const` |
| `rows` | 18426 |
| `filtered` | 100.0 |
| `Extra` | `Backward index scan` |

`EXPLAIN ANALYZE`：

```
-> Limit: 20 row(s)  (cost=2107 rows=20) (actual time=3.3..3.49 rows=20 loops=1)
    -> Index lookup on claim using idx_claim_status_created_at (status='SUBMITTED') (reverse)
       (cost=2107 rows=18426) (actual time=2.4..2.59 rows=20 loops=1)
```

解讀：

- `type=ref`：用等值條件定位到 `status='SUBMITTED'` 這一段索引
- `Backward index scan`：索引用 ASC 建立，但查詢是 DESC，MySQL **反向掃描**即可
  → **不需要**為 DESC 建立降序索引（只有 `a ASC, b DESC` 這種混合方向才需要）
- 只讀 20 筆就停（`rows=20` 的實際值），**沒有 filesort**
- 實際耗時 129ms → 3.49ms，**約 37 倍**

### `key_len = 82` 怎麼來的

```
status VARCHAR(20) + utf8mb4 → 20 × 4 = 80 bytes
可變長度字元欄位需要 2 bytes 記錄長度
                                    80 + 2 = 82
```

代表這次查詢**只用到索引的第一欄**（`status`）。`created_at` 沒出現在 `key_len`，
因為它不是過濾條件，只負責提供排序。

如果查詢改成 `WHERE status = ? AND created_at > ?`，`key_len` 會變成：

```
82（status） + 8（DATETIME(6) 在索引中佔 8 bytes） = 90
```

> 重點：「看 `key_len` 就知道複合索引實際用到第幾欄，不用猜。」

---

## 3. 查詢 B：只有排序，沒有等值條件

```sql
EXPLAIN SELECT id, claim_no, claimant_name, claim_amount, status, created_at, updated_at
FROM claim
ORDER BY created_at DESC
LIMIT 20;
```

### 為什麼 `(status, created_at)` 不夠

最左前綴原則：`(status, created_at)` 的第一欄是 `status`。
沒有 `status` 的等值條件時，無法定位到某一段，也就**無法用後面的 `created_at` 保證順序**。

所以需要第二個索引 `idx_claim_created_at (created_at)`。

### 加索引前（用 `IGNORE INDEX` 模擬）

> 索引已建立，為了重現「沒有索引」的計畫，用 `IGNORE INDEX` 讓優化器忽略它。
> 這是唯讀操作，不會改資料。

```sql
EXPLAIN ANALYZE SELECT id, claim_no, claimant_name, claim_amount, status, created_at, updated_at
FROM claim IGNORE INDEX (idx_claim_created_at)
ORDER BY created_at DESC LIMIT 20;
```

```
-> Limit: 20 row(s)  (cost=5076 rows=20) (actual time=25.9..25.9 rows=20 loops=1)
    -> Sort: claim.created_at DESC, limit input to 20 row(s) per chunk  (actual time=25.9..25.9 rows=20)
        -> Table scan on claim  (actual time=0.131..16.4 rows=50000 loops=1)
```

### 加索引後

| 欄位 | 值 |
|---|---|
| `type` | `index` |
| `key` | `idx_claim_created_at` |
| `key_len` | **8**（`DATETIME(6)`） |
| `rows` | 20 |
| `Extra` | `Backward index scan` |

```
-> Limit: 20 row(s)  (cost=0.0362 rows=20) (actual time=1.57..1.62 rows=20 loops=1)
    -> Index scan on claim using idx_claim_created_at (reverse)  (actual time=1.51..1.56 rows=20)
```

解讀：

- `type=index`：不是「掃全表」，而是「掃整個**索引**」，但因為索引順序就是 `created_at`，
  反向讀 20 筆就停，**沒有 filesort**
- `rows=20`：優化器知道有 `LIMIT 20`，而索引已提供順序，所以估計只讀 20 列
- 實際耗時 25.9ms → 1.62ms，**約 16 倍**

---

## 4. 覆蓋索引（Covering Index）

查詢只要的欄位全在索引裡，就不必「回表」拿資料：

```sql
EXPLAIN SELECT id, status, created_at
FROM claim
WHERE status = 'SUBMITTED'
ORDER BY created_at DESC
LIMIT 20;
```

| 欄位 | 值 |
|---|---|
| `type` | `ref` |
| `key` | `idx_claim_status_created_at` |
| `Extra` | `Backward index scan; Using index` |

`Using index` 就是覆蓋索引。為什麼 `id` 也在索引裡？因為 InnoDB 的**二級索引葉節點
隱含主鍵值**，所以 `(status, created_at)` 的索引實際上等於 `(status, created_at, id)`。

> 這也解釋了為什麼排序用 `created_at DESC, id DESC` 通常仍能走這條索引。

---

## 5. 統計值與估計誤差

- `rows = 18426` 是**估計值**，`EXPLAIN ANALYZE` 的實際值是 **10000**（5 萬 ÷ 5 種狀態）。
- 試過 `ANALYZE TABLE claim;` 與 `ANALYZE TABLE claim UPDATE HISTOGRAM ON status;`，
  `rows` 仍是 18426。
- 原因：`ref` access 的估計來自 index dive 的 `records_per_key`，它本身是抽樣結果；
  histogram 主要影響 `filtered`，不改變 `ref` 的列數估計。

結論：**`rows` 只能當參考，要看真實成本請用 `EXPLAIN ANALYZE`**（MySQL 8.0.18+）。

---

## 6. 索引設計原則（從這次實驗得到的）

| 原則 | 本次對應 |
|---|---|
| 等值條件欄位放前面，排序／範圍欄位放後面 | `(status, created_at)` |
| 複合索引的第一欄沒有條件時，後面欄位無法單獨使用 | 所以需要 `(created_at)` |
| ASC 索引能服務 DESC 排序（反向掃描） | `Backward index scan` |
| 覆蓋索引可避免回表 | `Using index` |
| `type=index` 不是全表掃描，但仍要確認是否只讀了少量列 | 查詢 B 的 `rows=20` |
| 索引有寫入成本（每個 INSERT 要維護 B+ tree） | 只為實際查詢路徑建立 |
| 估計值不可信，實際要看 `EXPLAIN ANALYZE` | 18426 vs 10000 |

## 7. 總結（三句話）

> 「5 萬筆資料，`status` 等值 + `created_at` 排序的分頁查詢，全表掃描加 filesort 是 129ms；
> 建立 `(status, created_at)` 複合索引後，反向掃描索引 3.49ms，快約 37 倍。
>
> 關鍵是索引順序：**等值欄在前、排序欄在後**；而且 ASC 索引就能服務 DESC 排序
> （`Backward index scan`），不需要降序索引。
>
> 我也用 `key_len` 確認查詢實際只用到索引的第一欄，並用 `EXPLAIN ANALYZE` 對照估計值與實際執行時間。」

---

## 8. D13：慢 SQL 排查（10,000 筆）

> 這一節的資料集是另外重建的 10,000 筆（`claim_no` 以 `D13` 開頭），
> 與前面 W1 的 5 萬筆分開記錄；結論相同，但數字以本節為準。

### 8.1 實驗 A：深分頁 offset

```sql
EXPLAIN ANALYZE
SELECT id, claim_no, status, created_at
FROM claim
ORDER BY created_at DESC, id DESC
LIMIT 20 OFFSET 9900;
```

| 指標 | 值 |
|---|---|
| 計畫 | `Table scan` → `Sort` → `Limit/Offset` |
| 實際讀取 | 10,000 列（排序輸入 9,920 列） |
| 實際時間 | 約 7.0–7.3 ms |

**為什麼不用 `idx_claim_created_at`？**

用 `FORCE INDEX` 強迫走索引：

```sql
EXPLAIN ANALYZE
SELECT id, claim_no, status, created_at
FROM claim FORCE INDEX (idx_claim_created_at)
ORDER BY created_at DESC, id DESC
LIMIT 20 OFFSET 9900;
```

| 指標 | 值 |
|---|---|
| 計畫 | `Index scan (reverse)`，掃 9,920 筆索引 |
| 實際時間 | **31.6 ms（比全表掃描更慢）** |

原因：`created_at` 索引只有 `(created_at, id)`，查詢要 `claim_no`、`status`，每一筆都要**回表**。
9,920 次隨機回表比「順序掃 10,000 列 + 排序」還貴，所以優化器選全表掃描是合理的。

> 重點：**「有索引」不等於「比較快」**。要看回表次數與 offset 大小。

### 8.2 實驗 A-2：keyset（cursor）分頁

先取第 496 頁最後一筆（`OFFSET 9919` = 跳過 9,919 列）：

```sql
SELECT created_at, id
FROM claim
ORDER BY created_at DESC, id DESC
LIMIT 1 OFFSET 9919;
```

```text
created_at = 2026-12-15 03:20:04.067685
id         = 9920
```

用這組值改寫：

```sql
EXPLAIN ANALYZE
SELECT id, claim_no, status, created_at
FROM claim
WHERE created_at < '2026-12-15 03:20:04.067685'
   OR (created_at = '2026-12-15 03:20:04.067685' AND id < 9920)
ORDER BY created_at DESC, id DESC
LIMIT 20;
```

```text
-> Limit: 20 row(s)  (cost=37 rows=20) (actual time=0.0945..0.128 rows=20 loops=1)
    -> Index range scan on claim using idx_claim_created_at (reverse),
       with index condition: (created_at < '2026-12-15 03:20:04.067685'
         or (created_at = '2026-12-15 03:20:04.067685' and id < 9920))
       (cost=37 rows=81) (actual time=0.0637..0.0961 rows=20 loops=1)
```

| 指標 | 值 |
|---|---|
| 計畫 | `Index range scan (reverse)` + index condition |
| 實際讀取 | **20 列** |
| 實際時間 | **0.128 ms**（索引掃描 0.0637–0.0961 ms） |
| 優化器估計 | `rows=81`（80 筆更舊 + cursor 本身） |

7.3 ms → 0.13 ms，**約 57 倍**；而且 offset 越大差距越大。

**踩到的坑**：第一次用的 cursor 是 `created_at = 03:02:04`，但 `MIN(created_at)` 是 `03:18:44`，
cursor 比整張表最舊的資料還舊，「比它更舊」自然是 0 列。
`id` 也要一起對：`LIMIT 1 OFFSET 9919` 回的是 `03:20:04.067685 / id=9920`。
cursor 不要自己推算時間，一定要從**同一份排序、同一頁邊界**的那一列整組取得。

### 8.3 實驗 B：non-sargable（函式包住欄位）

第一次用「今天」測試時，兩個計畫都掃 10,000 列，因為 10k 筆全部都是今天，範圍等於全部。
改成「昨天」才能看出差異：

```sql
-- 慢：欄位被函式包住
EXPLAIN ANALYZE
SELECT COUNT(*) FROM claim
WHERE DATE(created_at) = CURDATE() - INTERVAL 1 DAY;
```

```text
-> Covering index scan on claim using idx_claim_created_at
   (actual time=0.0614..5.45 rows=10000)
```

```sql
-- 快：欄位保持原樣，對常數做運算
EXPLAIN ANALYZE
SELECT COUNT(*) FROM claim
WHERE created_at >= CURDATE() - INTERVAL 1 DAY
  AND created_at <  CURDATE();
```

```text
-> Covering index range scan on claim using idx_claim_created_at
   over ('2026-12-14 00:00:00' <= created_at < '2026-12-15 00:00:00')
   (actual time=0.0088..0.0088 rows=0)
```

| 寫法 | 讀取列數 | 時間 |
|---|---|---|
| `DATE(created_at) = ...` | 10,000 | 6.55 ms |
| `created_at >= ... AND < ...` | 0 | 0.0107 ms |

> 隱式轉型（`VARCHAR` 欄位比數字）也會造成同樣的索引失效。

### 8.4 實驗 C：缺索引的等值查詢

```sql
EXPLAIN ANALYZE
SELECT id, claim_no, policy_no
FROM claim
WHERE policy_no = 'POL00000007';
```

```text
-> Filter: (claim.policy_no = 'POL00000007')  (actual time=0.103..3.84 rows=20)
    -> Table scan on claim  (actual time=0.0983..2.56 rows=10000)
```

| 狀態 | 計畫 | 讀取列數 | 時間 |
|---|---|---|---|
| 無索引 | `Table scan` + `Filter` | 10,000 | 3.84 ms |
| 加 `idx_demo_policy_no` | `Index lookup` | 20 | 0.07 ms |

約 **55 倍**。但這個索引量完就刪了：目前沒有「依保單號搜尋」的查詢路徑，
不該為假想需求付出寫入與空間成本。若 W3 真的加這個 API，再用 `V6__*.sql` 正式建立。

### 8.5 補充：有複合索引的查詢

```sql
EXPLAIN ANALYZE
SELECT id, claim_no, status, created_at
FROM claim
WHERE status = 'SUBMITTED'
ORDER BY created_at DESC, id DESC
LIMIT 20 OFFSET 1900;
```

```text
-> Limit/Offset: 20/1900 row(s)  (actual time=0.692..8.04 rows=1920)
    -> Index lookup on claim using idx_claim_status_created_at (status='SUBMITTED') (reverse)
```

- 沒有 filesort：`(status, created_at)` 的順序剛好符合 `status 等值 + created_at DESC`。
- 但 offset 1900 仍要讀 1,920 列 → 深分頁問題一樣存在。
- `id DESC` 沒有破壞索引順序，因為 InnoDB 二級索引隱含主鍵（等於 `status, created_at, id`）。

### 8.6 慢 SQL 排查清單

1. `EXPLAIN ANALYZE`，不要只看 `EXPLAIN` 的估計。
2. 比對 **actual rows（讀了多少）** 與 **回傳列數**；差距大就是沒篩乾淨。
3. `type=ALL`、`Using filesort`、`Using temporary` 是第一個警訊。
4. `filtered` 很低 → 選擇性差，或條件 non-sargable。
5. 欄位被函式／隱式轉型包住 → 索引失效。
6. 深分頁 `OFFSET` → 成本 O(offset)，改用 keyset。
7. 有索引仍慢 → 看回表次數；覆蓋索引或改寫查詢可能比加索引有效。
8. 改完用同一份資料、同一組參數重測，記錄 before／after。

### 8.7 D13 實測總表

| 實驗 | 寫法 | 讀取列數 | 時間 | 結論 |
|---|---|---|---|---|
| A offset | `LIMIT 20 OFFSET 9900` | 9,920（+sort） | 7.3 ms | 成本 O(offset) |
| A force index | 同上 + `FORCE INDEX` | 9,920（回表） | 31.6 ms | 索引不一定快 |
| A keyset | `created_at < ? OR (= ? AND id < ?)` | 20 | 0.13 ms | 深分頁解法（約 57 倍） |
| B 函式 | `DATE(created_at) = 昨天` | 10,000 | 6.55 ms | non-sargable |
| B 範圍 | `created_at >= 昨天 AND < 今天` | 0 | 0.01 ms | sargable |
| C 無索引 | `policy_no = ?` | 10,000 | 3.84 ms | 全表掃描 |
| C 有索引 | 同上 + index | 20 | 0.07 ms | 約 55 倍 |
| D 複合索引 | `status = ? ORDER BY ... OFFSET 1900` | 1,920 | 8.32 ms | 無 filesort，但 offset 仍貴 |
