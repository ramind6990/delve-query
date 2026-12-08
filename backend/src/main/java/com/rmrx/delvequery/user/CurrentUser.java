package com.rmrx.delvequery.user;

import java.security.Principal;

import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.stereotype.Component;

/**
 * Who is calling: the user named by the authenticated principal (the token's {@code sub}). The one place that maps a
 * principal to an {@link AppUser}.
 */
@Component
public class CurrentUser {

    private final UserStore users;

    public CurrentUser(UserStore users) {
        this.users = users;
    }

    /** @param principal the authenticated principal (a JWT authentication); never null behind the filter chain */
    public AppUser resolve(Principal principal) {
        if (principal == null) {
            throw new InsufficientAuthenticationException("Not logged in.");
        }
        return users.byUsername(principal.getName())
                .orElseThrow(() -> new InsufficientAuthenticationException(
                        "The user '" + principal.getName() + "' no longer exists."));
    }
}
