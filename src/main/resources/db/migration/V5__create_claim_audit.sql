CREATE TABLE claim_audit (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    claim_id    BIGINT       NOT NULL,
    action      VARCHAR(20)  NOT NULL,
    from_status VARCHAR(20)  NULL,
    to_status   VARCHAR(20)  NULL,
    assignee    VARCHAR(50)  NULL,
    actor       VARCHAR(50)  NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    KEY idx_claim_audit_claim (claim_id, id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;