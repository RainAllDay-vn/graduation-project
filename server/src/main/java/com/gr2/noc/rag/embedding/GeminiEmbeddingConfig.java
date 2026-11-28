package com.gr2.noc.rag.embedding;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Registers {@link GeminiEmbeddingModel} when {@code spring.ai.model.embedding=gemini}.
 */
@Configuration
@ConditionalOnProperty(name = "spring.ai.model.embedding", havingValue = "gemini")
@EnableConfigurationProperties(GeminiEmbeddingProperties.class)
@Slf4j
public class GeminiEmbeddingConfig {

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    public EmbeddingModel geminiEmbeddingModel(
            ObjectProvider<RestClient.Builder> restClientBuilderProvider,
            GeminiEmbeddingProperties properties
    ) {
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            log.warn("spring.ai.model.embedding=gemini is active, but GEMINI_API_KEY is empty. "
                    + "Vector indexing/search calls will fail until GEMINI_API_KEY is configured.");
        } else {
            log.info("Configured GeminiEmbeddingModel (model={}, dimensions={})",
                    properties.getModel(), properties.getDimensions());
        }
        RestClient.Builder builder = restClientBuilderProvider.getIfAvailable(RestClient::builder);
        return new GeminiEmbeddingModel(builder, properties);
    }
}
