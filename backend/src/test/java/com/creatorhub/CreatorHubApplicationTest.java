package com.creatorhub;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers
class CreatorHubApplicationTest {

    @Container
    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    private final JdbcClient jdbc;

    @Autowired
    CreatorHubApplicationTest(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Test
    void appliesTheLiquibaseBaselineOnPostgres() {
        String baselineTag = jdbc.sql("select tag from databasechangelog where id = :id")
                .param("id", "001-baseline")
                .query(String.class)
                .single();

        assertThat(baselineTag).isEqualTo("foundation");
    }
}
