package com.rmrx.delvequery.security;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code delveq.security.*}.
 *
 * @param jwtSecret the HS256 key (at least 32 bytes); blank = a random key per start, so tokens die on restart
 * @param tokenTtl  how long a token issued at login is valid
 * @param issuer    the token's {@code iss}, checked on every call
 */
@ConfigurationProperties("delveq.security")
public record SecurityProperties(@DefaultValue("") String jwtSecret,
                                 @DefaultValue("8h") Duration tokenTtl,
                                 @DefaultValue("delve-query") String issuer) {
}
