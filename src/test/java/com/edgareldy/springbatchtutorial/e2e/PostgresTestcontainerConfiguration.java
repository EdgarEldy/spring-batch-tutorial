package com.edgareldy.springbatchtutorial.e2e;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Supplies a real, ephemeral PostgreSQL 16 instance via Testcontainers for
 * integration and e2e tests that need the full Spring context (JPA, Flyway,
 * Spring Batch metadata schema), wired through {@code @ServiceConnection} so
 * Spring Boot resolves spring.datasource.* from the running container instead
 * of a hardcoded JDBC URL.
 * <p>
 * Also registers a {@code @Primary} {@link SyncTaskExecutor} under the
 * {@code payslipPartitionTaskExecutor} name. On branches where the
 * {@code calculatePayslips} step is partitioned (feature/parallel-processing
 * and later), that step uses a {@link org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor}
 * with a fixed pool size. When an IDE runs all tests in parallel, every
 * {@code @SpringBootTest} class shares the same cached
 * {@link org.springframework.context.ApplicationContext} and therefore the
 * same thread pool; concurrent tests compete for those threads, causing
 * multi-minute waits and DB lock contention on the shared Testcontainers
 * instance. The {@code SyncTaskExecutor} makes each partition worker run
 * inline in the calling thread, eliminating both issues. On earlier branches
 * where no such pool exists, this bean is simply unused.
 * <p>
 * Created by Edgar Muhamyangabo on 8/17/26
 * Author : Edgar Muhamyangabo
 * Date : 8/17/26
 * Project : spring-batch-tutorial
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestcontainerConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return new PostgreSQLContainer(DockerImageName.parse("postgres:16"));
    }

    @Bean
    @Primary
    TaskExecutor payslipPartitionTaskExecutor() {
        return new SyncTaskExecutor();
    }
}
