package com.rmrx.delvequery.user;

import static com.rmrx.delvequery.persistence.Databases.APP_SCHEMA;

import java.util.Map;
import java.util.Optional;

import com.rmrx.delvequery.persistence.Databases;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** Users ({@code app_user}). */
@Component
public class UserStore {

    public static final String APP_USER = APP_SCHEMA + ".app_user";

    private static final String BY_USERNAME = "SELECT id, username, role FROM " + APP_USER
                                              + " WHERE username = :username";
    private static final String BY_ID = "SELECT id, username, role FROM " + APP_USER + " WHERE id = :id";

    private static final RowMapper<AppUser> USER = (rs, n) ->
            new AppUser(rs.getLong("id"), rs.getString("username"), Role.of(rs.getString("role")));

    private final Databases databases;

    public UserStore(Databases databases) {
        this.databases = databases;
    }

    public Optional<AppUser> byUsername(String username) {
        return databases.app().query(BY_USERNAME, Map.of("username", username), USER).stream().findFirst();
    }

    public Optional<AppUser> byId(long id) {
        return databases.app().query(BY_ID, Map.of("id", id), USER).stream().findFirst();
    }
}
