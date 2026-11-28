package com.gr2.noc.rag.embedding;

import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.stream.IntStream;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GeminiEmbeddingModelTest {

    @Test
    void shouldEmbedAndNormalizeTruncatedVectors() {
        GeminiEmbeddingProperties props = new GeminiEmbeddingProperties();
        props.setApiKey("test-gemini-key");
        props.setModel("gemini-embedding-001");
        props.setDimensions(1536);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-001:batchEmbedContents"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("x-goog-api-key", "test-gemini-key"))
                .andExpect(content().string(containsString("\"outputDimensionality\":1536")))
                .andRespond(withSuccess("""
                        {
                          "embeddings": [
                            { "values": [3.0, 4.0] },
                            { "values": [0.0, 5.0] }
                          ]
                        }
                        """, MediaType.APPLICATION_JSON));

        GeminiEmbeddingModel model = new GeminiEmbeddingModel(builder, props);
        EmbeddingResponse response = model.call(new EmbeddingRequest(List.of("first", "second"), null));

        server.verify();
        assertEquals(1536, model.dimensions());
        List<Embedding> results = response.getResults();
        assertEquals(2, results.size());
        assertEquals(0, results.get(0).getIndex());
        assertEquals(0.6f, results.get(0).getOutput()[0], 1e-5f);
        assertEquals(0.8f, results.get(0).getOutput()[1], 1e-5f);
        assertEquals(1, results.get(1).getIndex());
        assertEquals(0.0f, results.get(1).getOutput()[0], 1e-5f);
        assertEquals(1.0f, results.get(1).getOutput()[1], 1e-5f);
    }

    @Test
    void shouldBatchRequestsOver100Items() {
        GeminiEmbeddingProperties props = new GeminiEmbeddingProperties();
        props.setApiKey("test-gemini-key");
        props.setDimensions(3072);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        String hundredVectors = "[" + "{\"values\":[1.0,0.0]},".repeat(99) + "{\"values\":[1.0,0.0]}]";
        server.expect(times(1), requestTo("https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-001:batchEmbedContents"))
                .andRespond(withSuccess("{\"embeddings\":" + hundredVectors + "}", MediaType.APPLICATION_JSON));
        server.expect(times(1), requestTo("https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-001:batchEmbedContents"))
                .andRespond(withSuccess("{\"embeddings\":[{\"values\":[0.0,2.0]}]}", MediaType.APPLICATION_JSON));

        GeminiEmbeddingModel model = new GeminiEmbeddingModel(builder, props);
        List<String> inputs = IntStream.range(0, 101).mapToObj(i -> "chunk-" + i).toList();
        EmbeddingResponse response = model.call(new EmbeddingRequest(inputs, null));

        server.verify();
        assertEquals(101, response.getResults().size());
        assertEquals(100, response.getResults().get(100).getIndex());
        assertEquals(2.0f, response.getResults().get(100).getOutput()[1], 1e-5f);
    }

    @Test
    void shouldFailClearlyWhenApiKeyMissing() {
        GeminiEmbeddingProperties props = new GeminiEmbeddingProperties();
        props.setApiKey("");
        GeminiEmbeddingModel model = new GeminiEmbeddingModel(RestClient.builder(), props);

        assertThrows(IllegalStateException.class, () -> model.embed("hello"));
    }
}
