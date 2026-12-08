package com.rmrx.delvequery.user;

import java.util.Locale;

/** What a user may do: ADMIN everything, STAFF the chat only. Carried in the token as {@code roles}. */
public enum Role {
    ADMIN, STAFF;

    /** The value stored in {@code app_user.role}. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The Spring Security authority ({@code hasRole('ADMIN')} checks {@code ROLE_ADMIN}). */
    public String authority() {
        return "ROLE_" + name();
    }

    public static Role of(String key) {
        return valueOf(key.toUpperCase(Locale.ROOT));
    }
}
