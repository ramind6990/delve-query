package com.rmrx.delvequery.metadata.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** CHECK definitions as {@code pg_get_constraintdef(oid, true)} prints them. */
class CheckValuesTest {

    @Test
    void anyArrayIsHowPostgresPrintsIn() {
        assertThat(CheckValues.parse(
                "CHECK (category = ANY (ARRAY['books'::text, 'electronics'::text, 'garden'::text]))", "category"))
                .containsExactly("books", "electronics", "garden");
        assertThat(CheckValues.parse("CHECK (currency = ANY (ARRAY['EUR'::bpchar, 'USD'::bpchar]))", "currency"))
                .containsExactly("EUR", "USD");
    }

    @Test
    void varcharColumnCastOnBothSides() {
        assertThat(CheckValues.parse(
                "CHECK (level::text = ANY (ARRAY['low'::character varying, 'high'::character varying]::text[]))",
                "level"))
                .containsExactly("low", "high");
    }

    @Test
    void enumAndNumberLists() {
        assertThat(CheckValues.parse(
                "CHECK (phase = ANY (ARRAY['pending'::order_status, 'paid'::order_status]))", "phase"))
                .containsExactly("pending", "paid");
        assertThat(CheckValues.parse("CHECK (code = ANY (ARRAY[1, 2, -3]))", "code"))
                .containsExactly("1", "2", "-3");
    }

    @Test
    void orChainAndPlainIn() {
        assertThat(CheckValues.parse(
                "CHECK (level = 'low'::text OR level = 'mid'::text OR level = 'high'::text)", "level"))
                .containsExactly("low", "mid", "high");
        assertThat(CheckValues.parse("CHECK (status IN ('a', 'b'))", "status")).containsExactly("a", "b");
        assertThat(CheckValues.parse("CHECK (status IN ('a'))", "status")).containsExactly("a");
        assertThat(CheckValues.parse("CHECK (kind IS NULL OR kind = 'x'::text)", "kind")).containsExactly("x");
    }

    @Test
    void quotesNotValidAndQuotedNames() {
        assertThat(CheckValues.parse("CHECK (tier = ANY (ARRAY['it''s'::text, 'b'::text])) NOT VALID", "tier"))
                .containsExactly("it's", "b");
        assertThat(CheckValues.parse("CHECK (\"Mixed Case\" = ANY (ARRAY['a'::text]))", "Mixed Case"))
                .containsExactly("a");
    }

    @Test
    void otherShapesGiveNoList() {
        assertThat(CheckValues.parse("CHECK (country_code ~ '^[A-Z]{2}$'::text)", "country_code")).isNull();
        assertThat(CheckValues.parse("CHECK (price_cents > 0)", "price_cents")).isNull();
        assertThat(CheckValues.parse(
                "CHECK (discount_pct >= 0::numeric AND discount_pct <= 100::numeric)", "discount_pct")).isNull();
        assertThat(CheckValues.parse("CHECK (status <> 'refunded'::order_status)", "status")).isNull();
        assertThat(CheckValues.parse("CHECK (level = 'a'::text OR other = 'b'::text)", "level")).isNull();
        assertThat(CheckValues.parse("CHECK (status IS NOT NULL)", "status")).isNull();
        assertThat(CheckValues.parse("CHECK (lower(level) = 'a'::text)", "level")).isNull();
        assertThat(CheckValues.parse("not a check", "x")).isNull();
    }
}
