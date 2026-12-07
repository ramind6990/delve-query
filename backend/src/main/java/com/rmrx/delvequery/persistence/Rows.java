package com.rmrx.delvequery.persistence;

import java.sql.Array;
import java.sql.SQLException;

import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.RowMapper;

/**
 * Row mappers for records: {@code snake_case} columns to record components, SQL text arrays to {@code String[]},
 * bigint arrays to {@code Long[]}.
 */
public final class Rows {

    private static final DefaultConversionService CONVERSIONS = new DefaultConversionService();

    static {
        CONVERSIONS.addConverter(Array.class, String[].class, Rows::toStrings);
        CONVERSIONS.addConverter(Array.class, Long[].class, Rows::toLongs);
    }

    private Rows() {
    }

    public static <T> RowMapper<T> of(Class<T> type) {
        DataClassRowMapper<T> mapper = new DataClassRowMapper<>(type);
        mapper.setConversionService(CONVERSIONS);
        return mapper;
    }

    private static Long[] toLongs(Array array) {
        try {
            return (Long[]) array.getArray();
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read SQL array", e);
        }
    }

    private static String[] toStrings(Array array) {
        try {
            return (String[]) array.getArray();
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read SQL array", e);
        }
    }
}
