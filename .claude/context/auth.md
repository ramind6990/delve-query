# Login, roles and permissions

## Decisions (2026-12-08)

- **Our own login, JWT bearer tokens.** `POST /api/auth/login` checks the password and issues an HS256 JWT valid for 8 h. Spring Security's OAuth2 resource server validates it on every other `/api` call and fills the security context. Stateless: no server session, no refresh token (log in again after 8 h).
- **Two roles**: `ADMIN` (everything) and `STAFF` (the chat only). Checked on the backend with `@PreAuthorize`, on the frontend with route guards (the frontend only hides; the backend decides).
- **Users created by the migrations** (`V11__auth.sql`): `admin/admin` (ADMIN) and `staff/staff` (STAFF). Passwords stored as `{bcrypt}…` (Spring's `DelegatingPasswordEncoder` format). Users are managed in migrations only.

## Backend (`com.rmrx.delvequery.security`)

- `SecurityConfig`: stateless filter chain, CSRF off. `POST /api/auth/login` open, every other `/api/**` call needs a token; `@EnableMethodSecurity`. HS256 `JwtEncoder`/`JwtDecoder` on one key (issuer checked). 401 and 403 answer in plain text like the other errors.
- `ChatSocketBearerTokenResolver`: the `Authorization: Bearer` header; on `/api/chat/ws` only, also `?access_token=` (browsers cannot set headers on a WebSocket handshake).
- `TokenService.issue(user)`: claims `iss`, `sub` (username), `uid`, `roles` (`["ADMIN"]` / `["STAFF"]`), `iat`, `exp`. The resource server turns `roles` into `ROLE_ADMIN` / `ROLE_STAFF` and names the principal after `sub`.
- `AuthService.login(username, password)`: a wrong username and a wrong password look the same (`401 Wrong username or password.`, with a dummy hash check for unknown users).
- `AuthController`: `POST /api/auth/login` `{username, password}` → `{token, expiresAt, user: {id, username, role}}`; `GET /api/auth/me` → `{id, username, role}`.
- `CurrentUser.resolve(principal)` (`user` package) maps the principal to the `app_user` row; the chat socket uses it at the handshake.
- Admin API: `@PreAuthorize("hasRole('ADMIN')")` on the harvest, agent, batch/pipeline, question, knowledge, document and packet controllers. Answering a question records the logged-in username as `answered_by`.

| Who | `/api/auth/me` | Chat socket | Every other `/api` |
|---|---|---|---|
| no token | 401 | 401 | 401 |
| STAFF | 200 | yes | 403 |
| ADMIN | 200 | yes | 200 |

Config (`delveq.security`): `jwt-secret` (`DELVEQ_JWT_SECRET`, at least 32 bytes; blank = a random key per start, so tokens die on restart), `token-ttl: 8h`, `issuer: delve-query`.

## Frontend (`frontend/src/app/auth`)

- `AuthStore`: the user, token and expiry (kept in `localStorage`), `restore()` at startup (stored token not expired → `GET /me`), `login()`, `logout()` (full reload to `/login`, which drops every store and socket), a timer that logs out at expiry.
- `authInterceptor`: adds the bearer token to `/api/` calls (not to the login); a 401 logs out ("session expired").
- Guards: `authGuard` (to `/login?returnUrl=…`), `roleGuard('ADMIN')` (else to `/chat`), `guestGuard` on `/login`.
- After login both roles land on `/chat`. ADMIN also gets the Harvest, Questions, Knowledge and Data Map tabs (Data Map once a harvest is done); the Chat tab shows only away from `/chat`. The chat socket sends the token as `access_token`.

## Tests

`AuthDevDbTest` (random port, application database only): the migration users log in with their role; wrong password 401; `/me` with and without a token; STAFF gets 403 on the admin API; the chat socket refuses a handshake without a token.
