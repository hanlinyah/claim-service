package com.example.claim.support;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 全測試共用的 MySQL 容器宣告。
 * interface 的欄位隱含 public static final，所以容器只會被建立一次，
 * 所有 @ImportTestcontainers 這個 interface 的測試類別共用同一個 instance。
 */
public interface MySqlTestcontainers {

    @Container
    @ServiceConnection
    MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
}