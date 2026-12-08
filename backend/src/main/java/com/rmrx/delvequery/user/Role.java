package com.rmrx.delvequery.user;

import java.util.Locale;

/** What a user may do. Not enforced yet (no login); stored on every user. */
public enum Role {
    ADMIN, USER;

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Role of(String key) {
        return valueOf(key.toUpperCase(Locale.ROOT));
    }
}
