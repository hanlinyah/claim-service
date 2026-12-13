package com.example.claim.support;

import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import com.redis.testcontainers.RedisContainer;

public interface RedisTestcontainers {

    @Container
    @ServiceConnection
    RedisContainer REDIS = new RedisContainer("redis:7.4");
}