-- Security audit 2026-11-14 #8: server-side revocation for the stateless JWT.
-- POST /auth/logout stamps this; JwtAuthenticationFilter rejects any token
-- whose iat is before it. NULL = nothing revoked. Whole seconds, because a
-- JWT's iat is whole seconds.
ALTER TABLE users ADD COLUMN tokens_valid_after TIMESTAMPTZ;
