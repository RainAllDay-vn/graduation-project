package com.gr2.noc.source.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;

/**
 * Ensures PostgreSQL check constraints on source_sync_history allow STREAM trigger type
 * on databases initialized prior to adding {@link com.gr2.noc.source.enums.SyncTriggerType#STREAM}.
 */
@Component
@Order(5)
@RequiredArgsConstructor
@Slf4j
public class SourceSchemaInitializer implements CommandLineRunner {

    private final DataSource dataSource;

    @Override
    public void run(String... args) {
        try (Connection conn = dataSource.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product == null || !product.equalsIgnoreCase("PostgreSQL")) {
                return;
            }
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE source_sync_history DROP CONSTRAINT IF EXISTS source_sync_history_trigger_type_check");
                stmt.execute("""
                        ALTER TABLE source_sync_history
                        ADD CONSTRAINT source_sync_history_trigger_type_check
                        CHECK (trigger_type IN ('SCHEDULED', 'MANUAL', 'RETRY', 'STREAM'))
                        """);
                log.debug("Verified source_sync_history_trigger_type_check includes STREAM.");
            }
        } catch (Exception e) {
            log.warn("Could not verify source_sync_history check constraint: {}", e.getMessage());
        }
    }
}
