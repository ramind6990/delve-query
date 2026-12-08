package com.rmrx.delvequery.security;

import java.security.Principal;
import java.time.Instant;

import com.rmrx.delvequery.security.AuthService.LoggedIn;
import com.rmrx.delvequery.user.AppUser;
import com.rmrx.delvequery.user.CurrentUser;
import com.rmrx.delvequery.user.Role;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Login ({@code POST /api/auth/login}, open: 401 on a wrong username or password) and the logged-in user
 * ({@code GET /api/auth/me}, which the frontend calls to restore its session from a stored token).
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public record LoginRequest(String username, String password) {
    }

    /** The logged-in user. */
    public record Me(long id, String username, Role role) {
        static Me of(AppUser user) {
            return new Me(user.id(), user.username(), user.role());
        }
    }

    public record LoginResponse(String token, Instant expiresAt, Me user) {
    }

    private final AuthService auth;
    private final CurrentUser currentUser;

    public AuthController(AuthService auth, CurrentUser currentUser) {
        this.auth = auth;
        this.currentUser = currentUser;
    }

    @PostMapping("/login")
    public LoginResponse login(@RequestBody LoginRequest request) {
        LoggedIn in = auth.login(request.username(), request.password());
        return new LoginResponse(in.token().token(), in.token().expiresAt(), Me.of(in.user()));
    }

    @GetMapping("/me")
    @PreAuthorize("hasAnyRole('ADMIN', 'STAFF')")
    public Me me(Principal principal) {
        return Me.of(currentUser.resolve(principal));
    }

    @ExceptionHandler(AuthenticationException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public String unauthorized(AuthenticationException e) {
        return e.getMessage();
    }
}
