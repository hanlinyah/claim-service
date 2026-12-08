### 建立假資料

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

### 確認假資料

```sql
SELECT status, COUNT(*) FROM claim GROUP BY status; 
SELECT COUNT(*) FROM claim;
```

### 加載V2索引前

```sql
EXPLAIN SELECT id, claim_no, claimant_name, claim_amount, status, created_at, updated_at
FROM claim WHERE status = 'SUBMITTED' ORDER BY created_at DESC LIMIT 20;
```

 | id | select_type | table | partitions | type | possible_keys | key | key_len | ref | rows | filtered | Extra |                  
 |---|---|---|---|---|---|---|---|---|---|---|---|
 | 1 | SIMPLE | claim | NULL | ALL | NULL | NULL | NULL | NULL | 49878 | 10.0 | Using where; Using filesort |

 ```sql
EXPLAIN ANALYZE SELECT id, claim_no, claimant_name, claim_amount, status, created_at, updated_at
FROM claim WHERE status = 'SUBMITTED' ORDER BY created_at DESC LIMIT 20;
```

-> Limit: 20 row(s)  (cost=5076 rows=20) (actual time=129..129 rows=20 loops=1)
    -> Sort: claim.created_at DESC, limit input to 20 row(s) per chunk  (cost=5076 rows=49878) (actual time=129..129 rows=20 loops=1)
        -> Filter: (claim.`status` = 'SUBMITTED')  (cost=5076 rows=49878) (actual time=2.63..117 rows=10000 loops=1)
            -> Table scan on claim  (cost=5076 rows=49878) (actual time=2.5..112 rows=50000 loops=1)


### 加載V2索引後

```sql
EXPLAIN SELECT id, claim_no, claimant_name, claim_amount, status, created_at, updated_at
FROM claim WHERE status = 'SUBMITTED' ORDER BY created_at DESC LIMIT 20;
```

 | id | select_type | table | partitions | type | possible_keys | key | key_len | ref | rows | filtered | Extra |                  
 |---|---|---|---|---|---|---|---|---|---|---|---|
 | 1 | SIMPLE | claim | NULL | ref | idx_claim_status_created_at | idx_claim_status_created_at | 82 | const | 18426 | 100.0 | Backward index scan |

 ```sql
EXPLAIN ANALYZE SELECT id, claim_no, claimant_name, claim_amount, status, created_at, updated_at
FROM claim WHERE status = 'SUBMITTED' ORDER BY created_at DESC LIMIT 20;
```

-> Limit: 20 row(s)  (cost=2107 rows=20) (actual time=3.3..3.49 rows=20 loops=1)
    -> Index lookup on claim using idx_claim_status_created_at (status='SUBMITTED') (reverse)  (cost=2107 rows=18426) (actual time=2.4..2.59 rows=20 loops=1)
