package com.rmrx.delvequery.user;

/** A user of the application ({@code app_user}). */
public record AppUser(long id, String username, Role role) {
}
