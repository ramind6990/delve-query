package com.rmrx.delvequery.metadata.knowledge;

/**
 * PII detection as SQL expressions, one source for every stage and both sides (our database and the targets).
 * Each method takes a SQL text expression and returns a boolean expression ({@code hint} returns a {@code pii_kind}).
 * Expressions use the vocabulary parameters ({@code :email}, …), so callers pass {@link Vocabulary#PARAMS}.
 */
public final class PiiDetection {

    private static final String HINT = """
            (SELECT CASE
                 WHEN h.n ~ '_(password|passwd|pwd|secret|api_?key|access_?key|secret_?key|private_?key|token|access_?token|refresh_?token|otp)_'
                     THEN :secret
                 WHEN h.n ~ '_e_?mail(_?address)?_' THEN :email
                 WHEN h.n ~ '_(phone|telephone|tel|fax|msisdn)(_?(number|no|nr))?_' OR h.n ~ '_mobile_?(number|no|nr|phone)_'
                      OR h.n = '_mobile_' THEN :phone
                 WHEN h.n ~ '_(ip|ip_?address|ipv4|ipv6|remote_?addr)_' THEN :ip_address
                 WHEN h.n ~ '_(mac_?address|device_?id|imei)_' THEN :device_id
                 WHEN h.n ~ '_(birth|birth_?date|birth_?day|date_of_birth|dob)_' THEN :birth_date
                 WHEN h.n ~ '_(ssn|social_security(_number)?|passport(_?(number|no))?|national_?id|tax_?id|tin)_'
                     THEN :national_id
                 WHEN h.n ~ '_(card_?number|cc_?number|credit_?card(_?number)?|cvv|cvc)_' THEN :payment_card
                 WHEN h.n ~ '_(iban|bank_?account(_?(number|no))?)_' THEN :bank_account
                 WHEN h.n ~ '_(first|last|full|middle|given|family|maiden|nick|display|user|contact|customer|person|sur)_?name_'
                     THEN :person_name
                 WHEN h.n ~ '_(address|street|addr|city|zip|zip_?code|post_?code|postal_?code|house_?number)_'
                     THEN :address
             END
             FROM (SELECT '_' || lower(regexp_replace(regexp_replace(%s, '([a-z0-9])([A-Z])', '\\1_\\2', 'g'),
                                                      '[^A-Za-z0-9]+', '_', 'g')) || '_' AS n) h)""";

    private PiiDetection() {
    }

    /**
     * The {@code pii_kind} hinted by a name (column name, comment, JSON key path), or null. The name is normalized to
     * lower-case words between underscores ({@code customerEmail}, {@code customer-email} → {@code _customer_email_})
     * and matched word by word, first match wins. Hints over-flag on purpose: a wrong hint only hides values.
     * A bare {@code name} is not a hint ({@code products.name}); {@code full_name}, {@code customer_name} … are.
     */
    public static String hint(String expr) {
        return HINT.formatted(expr);
    }

    /** The whole value is an email address (loose: any non-space around {@code @} and a dot). */
    public static String isEmail(String expr) {
        return "(" + expr + " ~ '^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$')";
    }

    /** An email address anywhere in the text. */
    public static String containsEmail(String expr) {
        return "(" + expr + " ~ '[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}')";
    }

    /** The whole value is an international phone number ({@code +} and at least 8 digits or separators). */
    public static String isPhone(String expr) {
        return "(" + expr + " ~ '^\\+[1-9][0-9 ().-]{6,}[0-9]$')";
    }

    /** An international phone number anywhere in the text. National numbers without {@code +} are not detected. */
    public static String containsPhone(String expr) {
        return "(" + expr + " ~ '\\+[1-9][0-9 ().-]{6,}[0-9]')";
    }

    /** A MAC address (6 or 8 hex pairs). */
    public static String isMac(String expr) {
        return "(" + expr + " ~* '^[0-9a-f]{2}([:-][0-9a-f]{2}){5}([:-][0-9a-f]{2}){0,2}$')";
    }

    /** An IPv4 address or network, or an IPv6 one (with a hex letter or {@code ::}, so {@code 17:00:00} is not one). */
    public static String isIp(String expr) {
        return "(" + expr + " ~ '^\\d{1,3}(\\.\\d{1,3}){3}(/\\d{1,2})?$'"
                + " OR " + expr + " ~* '^(?=.*(::|[a-f]))[0-9a-f]{0,4}(:[0-9a-f]{0,4}){2,7}(/\\d{1,3})?$')";
    }

    /** An IPv4 address anywhere in the text. */
    public static String containsIpv4(String expr) {
        return "(" + expr + " ~ '(^|[^0-9.])[0-9]{1,3}(\\.[0-9]{1,3}){3}($|[^0-9.])')";
    }

    /** A payment card number: 13–19 digits in groups of four, passing the Luhn check. */
    public static String isCard(String expr) {
        String digits = "regexp_replace(" + expr + ", '[^0-9]', '', 'g')";
        return "(" + expr + " ~ '^[0-9]{4}([ -]?[0-9]{4}){2}[ -]?[0-9]{1,7}$'"
                + " AND char_length(" + digits + ") BETWEEN 13 AND 19"
                + " AND (SELECT sum(CASE WHEN u.o % 2 = 0 THEN u.d * 2 / 10 + u.d * 2 % 10 ELSE u.d END) % 10 = 0"
                + " FROM unnest(string_to_array(reverse(" + digits + "), NULL)::int[]) WITH ORDINALITY AS u(d, o)))";
    }

    /** An IBAN: country, check digits, 11–30 letters or digits (spaces allowed), passing the mod-97 check. */
    public static String isIban(String expr) {
        return "(upper(" + expr + ") ~ '^[A-Z]{2}\\d{2}( ?[A-Z0-9]){11,30}$'"
                + " AND (SELECT nullif(string_agg(CASE WHEN u.ch ~ '^[0-9]$' THEN u.ch"
                + " WHEN u.ch ~ '^[A-Z]$' THEN (ascii(u.ch) - 55)::text ELSE '' END, '' ORDER BY u.o), '')::numeric % 97 = 1"
                + " FROM (SELECT upper(replace(" + expr + ", ' ', ''))) AS x(iban)"
                + " CROSS JOIN LATERAL unnest(string_to_array(substr(x.iban, 5) || substr(x.iban, 1, 4), NULL))"
                + " WITH ORDINALITY AS u(ch, o)))";
    }

    /** Any PII pattern above matches the value. */
    public static String anyPattern(String expr) {
        return "(" + String.join(" OR ", isEmail(expr), containsEmail(expr), containsPhone(expr), isIp(expr),
                containsIpv4(expr), isMac(expr), isCard(expr), isIban(expr)) + ")";
    }
}
