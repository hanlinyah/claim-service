CREATE TABLE claim (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    claim_no      VARCHAR(32)   NOT NULL,
    policy_no     VARCHAR(32)   NOT NULL,
    claimant_name VARCHAR(50)   NOT NULL,
    claim_amount  DECIMAL(15,2) NOT NULL,
    status        VARCHAR(20)   NOT NULL,
    created_at    DATETIME(6)   NOT NULL,
    updated_at    DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_claim_claim_no (claim_no)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;