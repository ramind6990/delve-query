package com.rmrx.delvequery.chat.session;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code delveq.chat.session.*}: how long a session goes on.
 *
 * @param maxQuestions the session is cleared right after the answer to its {@code maxQuestions}-th question
 * @param warnBefore   the user is told the session is nearly full when this many questions are left (1 = warn after
 *                     the answer to question {@code maxQuestions - 1}: "one more question")
 */
@ConfigurationProperties("delveq.chat.session")
public record ChatSessionProperties(
        @DefaultValue("20") int maxQuestions,
        @DefaultValue("1") int warnBefore) {
}
