package com.gr2.noc.rag.config;

import com.gr2.noc.document.enums.IndexingStatus;
import com.gr2.noc.document.model.TechnicalDocument;
import com.gr2.noc.document.repository.TechnicalDocumentRepository;
import com.gr2.noc.rag.service.TechnicalDocVectorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Ensures READY documents already present in PostgreSQL are indexed into pgvector
 * when vector indexing is enabled in dev (e.g. after switching embedding from none to gemini).
 */
@Component
@Profile("dev")
@Order(6)
@ConditionalOnProperty(name = "app.rag.indexing-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class RagVectorBackfillInitializer implements CommandLineRunner {

    private final ObjectProvider<VectorStore> vectorStoreProvider;
    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;
    private final TechnicalDocumentRepository documentRepository;
    private final TechnicalDocVectorService technicalDocVectorService;

    @Value("${spring.ai.vectorstore.pgvector.table-name:technical_doc_embeddings}")
    private String vectorTableName;

    @Override
    public void run(String... args) {
        if (vectorStoreProvider.getIfAvailable() == null) {
            return;
        }
        JdbcTemplate jdbcTemplate = jdbcTemplateProvider.getIfAvailable();
        if (jdbcTemplate == null) {
            return;
        }

        Set<String> indexedDocIds = loadIndexedDocumentIds(jdbcTemplate);
        List<TechnicalDocument> readyDocs = documentRepository.findByIndexingStatusOrderByCreatedAtDesc(IndexingStatus.READY);
        int backfilled = 0;
        for (TechnicalDocument doc : readyDocs) {
            if (!indexedDocIds.contains(doc.getId()) && doc.getContent() != null && !doc.getContent().isBlank()) {
                technicalDocVectorService.indexDocument(doc);
                backfilled++;
            }
        }
        if (backfilled > 0) {
            log.info("Backfilled vector embeddings for {} existing READY document(s).", backfilled);
        }
    }

    private Set<String> loadIndexedDocumentIds(JdbcTemplate jdbcTemplate) {
        if (!vectorTableName.matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
            return Set.of();
        }
        try {
            String sql = "SELECT DISTINCT (metadata::jsonb)->>'documentId' FROM " + vectorTableName
                    + " WHERE (metadata::jsonb)->>'documentId' IS NOT NULL";
            return new HashSet<>(jdbcTemplate.queryForList(sql, String.class));
        } catch (Exception e) {
            log.debug("Could not inspect existing vector rows in {}: {}", vectorTableName, e.getMessage());
            return Set.of();
        }
    }
}
