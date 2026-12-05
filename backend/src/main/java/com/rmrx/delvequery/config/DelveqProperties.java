package com.rmrx.delvequery.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code delveq.*} settings. {@link #datasources} are the target databases to harvest,
 * never the application's own database ({@code spring.datasource}).
 */
@ConfigurationProperties("delveq")
public record DelveqProperties(
        String activeDatasource,
        @DefaultValue("30s") Duration statementTimeout,
        @DefaultValue("5s") Duration lockTimeout,
        Map<String, Target> datasources) {

    public DelveqProperties {
        datasources = datasources == null ? Map.of() : Map.copyOf(datasources);
    }

    /** One target database. Empty {@code schemas} means all non-system schemas. */
    public record Target(String url, String username, String password, List<String> schemas) {

        public Target {
            schemas = schemas == null ? List.of() : List.copyOf(schemas);
        }
    }
}
