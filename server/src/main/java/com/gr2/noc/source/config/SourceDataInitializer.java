package com.gr2.noc.source.config;

import com.gr2.noc.source.enums.SourceAuthType;
import com.gr2.noc.source.enums.SourceStatus;
import com.gr2.noc.source.enums.SourceType;
import com.gr2.noc.source.model.ExternalSource;
import com.gr2.noc.source.repository.ExternalSourceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Seeds the mock REST and RabbitMQ external data sources on startup (dev profile only).
 */
@Component
@Profile("dev")
@Order(6)
@RequiredArgsConstructor
@Slf4j
public class SourceDataInitializer implements CommandLineRunner {

    private final ExternalSourceRepository sourceRepository;

    @Value("${app.sources.mock.endpoint-url:http://localhost:8001/events}")
    private String mockEndpointUrl;

    @Value("${app.sources.mock.api-key:${MOCK_API_KEY:noc-mock-dev-key}}")
    private String mockApiKey;

    @Value("${app.sources.mock-mq.broker-address:localhost:5672}")
    private String mockMqBrokerAddress;

    @Value("${app.sources.mock-mq.topic:mock.mq.events}")
    private String mockMqTopic;

    @Override
    @Transactional
    public void run(String... args) {
        if (!sourceRepository.existsById("DS-MOCK-01")
                && !sourceRepository.existsByNameIgnoreCase("Mock FastAPI Source")) {
            log.info("Seeding dev mock REST data source...");
            seedMockSource();
            log.info("Successfully seeded mock REST data source (DS-MOCK-01).");
        }

        if (!sourceRepository.existsById("DS-MOCK-MQ-01")
                && !sourceRepository.existsByNameIgnoreCase("Mock RabbitMQ Source")) {
            log.info("Seeding dev mock MQ data source...");
            seedMockMqSource();
            log.info("Successfully seeded mock MQ data source (DS-MOCK-MQ-01).");
        }
    }

    private void seedMockSource() {
        ExternalSource source = ExternalSource.builder()
                .id("DS-MOCK-01")
                .name("Mock FastAPI Source")
                .type(SourceType.REST)
                .endpointUrl(mockEndpointUrl)
                .pollIntervalSeconds(5)
                .status(SourceStatus.PENDING_FIRST_SYNC)
                .authType(SourceAuthType.API_KEY)
                .authToken(mockApiKey)
                .createdAt(Instant.now())
                .build();
        if (source == null) {
            return;
        }
        sourceRepository.save(source);
    }

    private void seedMockMqSource() {
        ExternalSource mqSource = ExternalSource.builder()
                .id("DS-MOCK-MQ-01")
                .name("Mock RabbitMQ Source")
                .type(SourceType.MQ)
                .brokerAddress(mockMqBrokerAddress)
                .topic(mockMqTopic)
                .consumerGroup("noc-mock-mq-consumer")
                .status(SourceStatus.PENDING_FIRST_SYNC)
                .authType(SourceAuthType.NONE)
                .createdAt(Instant.now())
                .build();
        if (mqSource == null) {
            return;
        }
        sourceRepository.save(mqSource);
    }
}
