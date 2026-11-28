package com.gr2.noc.rag.embedding;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for Google Gemini's text embedding endpoint.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.rag.gemini")
public class GeminiEmbeddingProperties {

    private String apiKey = "";
    private String baseUrl = "https://generativelanguage.googleapis.com";
    private String model = "gemini-embedding-001";
    private int dimensions = 1536;
}
