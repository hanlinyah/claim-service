CREATE TABLE claim_payout (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    claim_id        BIGINT        NOT NULL,
    idempotency_key VARCHAR(64)   NOT NULL,
    amount          DECIMAL(15,2) NOT NULL,
    status          VARCHAR(20)   NOT NULL,
    paid_at         DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_claim_payout_claim (claim_id),
    UNIQUE KEY uk_claim_payout_idem (claim_id, idempotency_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;