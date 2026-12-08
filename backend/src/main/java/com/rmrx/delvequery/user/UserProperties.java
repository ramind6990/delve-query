package com.rmrx.delvequery.user;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code delveq.users.*}.
 *
 * @param defaultUsername the user every connection acts as until there is a login
 */
@ConfigurationProperties("delveq.users")
public record UserProperties(@DefaultValue("admin") String defaultUsername) {
}
