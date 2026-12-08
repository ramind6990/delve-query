package com.rmrx.delvequery.security;

import java.util.Optional;

import com.rmrx.delvequery.security.TokenService.IssuedToken;
import com.rmrx.delvequery.user.AppUser;
import com.rmrx.delvequery.user.UserStore;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Login: checks the password and issues a token. */
@Service
public class AuthService {

    static final String WRONG_CREDENTIALS = "Wrong username or password.";

    /** A successful login. */
    public record LoggedIn(IssuedToken token, AppUser user) {
    }

    private final UserStore users;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    /** Checked against when the user does not exist, so the answer takes as long either way. */
    private final String dummyHash;

    public AuthService(UserStore users, PasswordEncoder passwords, TokenService tokens) {
        this.users = users;
        this.passwords = passwords;
        this.tokens = tokens;
        this.dummyHash = passwords.encode("not-a-password");
    }

    /** @throws BadCredentialsException when the username or password is wrong (or the user cannot log in) */
    public LoggedIn login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            throw new BadCredentialsException(WRONG_CREDENTIALS);
        }
        String name = username.strip();
        Optional<String> hash = users.passwordHash(name);
        boolean matches = passwords.matches(password, hash.orElse(dummyHash));
        if (hash.isEmpty() || !matches) {
            throw new BadCredentialsException(WRONG_CREDENTIALS);
        }
        AppUser user = users.byUsername(name).orElseThrow(() -> new BadCredentialsException(WRONG_CREDENTIALS));
        return new LoggedIn(tokens.issue(user), user);
    }
}
