package com.rmrx.delvequery.document;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code delveq.document.*}. The embedding model itself is Spring AI's ({@code spring.ai.openai.embedding.*}); the
 * same model must embed the documents and, later, the assistant's questions.
 *
 * @param embeddingBatchSize texts sent to the embedding model per request
 */
@ConfigurationProperties("delveq.document")
public record DocumentProperties(@DefaultValue("100") int embeddingBatchSize) {
}
