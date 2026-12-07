package com.rmrx.delvequery.document;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.stereotype.Component;

/**
 * Turns texts into vectors with the configured embedding model, in batches. Shared: harvest embeds the documents,
 * the assistant agent will embed its questions with the same model.
 */
@Component
public class Embedder {

    /** Vectors in input order, the model that made them and the input tokens it counted. */
    public record Embedded(List<float[]> vectors, String model, long promptTokens) {
    }

    private final EmbeddingModel model;
    private final DocumentProperties props;

    public Embedder(EmbeddingModel model, DocumentProperties props) {
        this.model = model;
        this.props = props;
    }

    public Embedded embed(List<String> texts) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        String modelName = null;
        long tokens = 0;
        int size = Math.max(1, props.embeddingBatchSize());
        for (int from = 0; from < texts.size(); from += size) {
            List<String> batch = texts.subList(from, Math.min(texts.size(), from + size));
            EmbeddingResponse response = model.embedForResponse(batch);
            if (response.getResults().size() != batch.size()) {
                throw new IllegalStateException("Embedding model returned " + response.getResults().size()
                                                + " vectors for " + batch.size() + " texts");
            }
            response.getResults().forEach(r -> vectors.add(r.getOutput()));
            EmbeddingResponseMetadata meta = response.getMetadata();
            if (meta != null) {
                if (meta.getModel() != null && !meta.getModel().isBlank()) {
                    modelName = meta.getModel();
                }
                if (meta.getUsage() != null && meta.getUsage().getPromptTokens() != null) {
                    tokens += meta.getUsage().getPromptTokens();
                }
            }
        }
        return new Embedded(vectors, modelName == null ? "unknown" : modelName, tokens);
    }

    /** One text (a question, later). */
    public float[] embed(String text) {
        return embed(List.of(text)).vectors().getFirst();
    }

    /** pgvector's text form, {@code [0.1,0.2,…]}, for {@code CAST(:v AS delveq.vector)}. */
    public static String literal(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 12).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        return sb.append(']').toString();
    }
}
