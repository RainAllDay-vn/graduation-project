package com.gr2.noc.rag.embedding;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.AbstractEmbeddingModel;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.http.MediaType;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring AI {@link org.springframework.ai.embedding.EmbeddingModel} backed by Google Gemini's
 * native {@code :batchEmbedContents} REST endpoint, supporting Matryoshka dimension reduction
 * (e.g., 1536) and L2 normalization for truncated embeddings.
 */
@Slf4j
public class GeminiEmbeddingModel extends AbstractEmbeddingModel {

    private static final int MAX_BATCH_SIZE = 100;
    private static final int FULL_GEMINI_DIMENSIONS = 3072;

    private final RestClient restClient;
    private final GeminiEmbeddingProperties properties;

    public GeminiEmbeddingModel(RestClient.Builder restClientBuilder, GeminiEmbeddingProperties properties) {
        Assert.notNull(restClientBuilder, "restClientBuilder must not be null");
        Assert.notNull(properties, "properties must not be null");
        String baseUrl = properties.getBaseUrl() != null
                ? properties.getBaseUrl().replaceAll("/+$", "")
                : "https://generativelanguage.googleapis.com";
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.properties = properties;
        this.embeddingDimensions.set(properties.getDimensions());
    }

    @Override
    public int dimensions() {
        return properties.getDimensions();
    }

    @Override
    public float[] embed(Document document) {
        Assert.notNull(document, "Document must not be null");
        return embed(document.getFormattedContent(MetadataMode.EMBED));
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        Assert.notNull(request, "EmbeddingRequest must not be null");
        List<String> instructions = request.getInstructions();
        if (instructions == null || instructions.isEmpty()) {
            return new EmbeddingResponse(List.of());
        }
        String apiKey = properties.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                    "GEMINI_API_KEY is not configured. Set GEMINI_API_KEY in server/.env or environment variables.");
        }

        int dimensions = properties.getDimensions();
        String modelName = normalizeModelName(properties.getModel());
        List<Embedding> embeddings = new ArrayList<>(instructions.size());

        for (int start = 0; start < instructions.size(); start += MAX_BATCH_SIZE) {
            int end = Math.min(start + MAX_BATCH_SIZE, instructions.size());
            List<String> batch = instructions.subList(start, end);
            BatchEmbedResponse response = invokeBatchEmbed(modelName, batch, dimensions, apiKey);
            if (response == null || response.embeddings() == null || response.embeddings().size() != batch.size()) {
                throw new IllegalStateException("Unexpected response from Gemini embedding API");
            }
            for (int i = 0; i < batch.size(); i++) {
                float[] vector = toFloatArray(response.embeddings().get(i).values(), dimensions);
                embeddings.add(new Embedding(vector, start + i));
            }
        }
        return new EmbeddingResponse(embeddings);
    }

    private BatchEmbedResponse invokeBatchEmbed(String modelName, List<String> texts, int dimensions, String apiKey) {
        List<EmbedContentRequest> requests = texts.stream()
                .map(text -> new EmbedContentRequest(
                        "models/" + modelName,
                        new Content(List.of(new Part(text))),
                        dimensions > 0 ? dimensions : null))
                .toList();

        return restClient.post()
                .uri("/v1beta/models/{model}:batchEmbedContents", modelName)
                .header("x-goog-api-key", apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new BatchEmbedRequest(requests))
                .retrieve()
                .body(BatchEmbedResponse.class);
    }

    private static String normalizeModelName(String model) {
        if (model == null || model.isBlank()) {
            return "gemini-embedding-001";
        }
        return model.startsWith("models/") ? model.substring("models/".length()) : model.trim();
    }

    private static float[] toFloatArray(List<Double> values, int dimensions) {
        if (values == null || values.isEmpty()) {
            throw new IllegalStateException("Gemini returned an empty embedding vector");
        }
        float[] vector = new float[values.size()];
        double sumSquares = 0.0;
        for (int i = 0; i < values.size(); i++) {
            float v = values.get(i).floatValue();
            vector[i] = v;
            sumSquares += (double) v * v;
        }
        // Truncated Matryoshka embeddings (< 3072 dims) are not pre-normalized by Gemini.
        if (dimensions > 0 && dimensions < FULL_GEMINI_DIMENSIONS && sumSquares > 0.0) {
            float norm = (float) Math.sqrt(sumSquares);
            for (int i = 0; i < vector.length; i++) {
                vector[i] /= norm;
            }
        }
        return vector;
    }

    record BatchEmbedRequest(List<EmbedContentRequest> requests) {
    }

    record EmbedContentRequest(String model, Content content, Integer outputDimensionality) {
    }

    record Content(List<Part> parts) {
    }

    record Part(String text) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record BatchEmbedResponse(List<ContentEmbedding> embeddings) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ContentEmbedding(List<Double> values) {
    }
}
