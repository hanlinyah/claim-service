-- A：等值（status）+ 排序（created_at）
CREATE INDEX idx_claim_status_created_at ON claim (status, created_at);

-- B：只有排序，沒有等值條件
CREATE INDEX idx_claim_created_at ON claim (created_at);