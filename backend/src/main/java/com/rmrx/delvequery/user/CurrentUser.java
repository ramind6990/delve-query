package com.rmrx.delvequery.user;

import java.security.Principal;

import org.springframework.stereotype.Component;

/**
 * Who is calling. There is no login yet, so everyone is the configured default user
 * ({@code delveq.users.default-username}); once authentication exists, the principal decides here, and only here.
 */
@Component
public class CurrentUser {

    private final UserStore users;
    private final UserProperties props;

    public CurrentUser(UserStore users, UserProperties props) {
        this.users = users;
        this.props = props;
    }

    /** @param principal the authenticated principal; ignored until there is a login */
    public AppUser resolve(Principal principal) {
        return users.byUsername(props.defaultUsername())
                .orElseThrow(() -> new IllegalStateException("The default user '" + props.defaultUsername()
                                                             + "' does not exist in app_user"));
    }
}
