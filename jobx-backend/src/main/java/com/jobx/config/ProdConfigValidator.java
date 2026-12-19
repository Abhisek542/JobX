package com.jobx.config;

import com.jobx.security.JwtService;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Refuses to start a misconfigured deployment (production-deployment.md §3).
 *
 * Runs as an EnvironmentPostProcessor, registered in META-INF/spring.factories,
 * so it sees the fully loaded config (application.yml + the profile file + env
 * vars) BEFORE the DataSource, Flyway or any bean exists: a bad env var fails a
 * deploy in about a second without touching the database, and Render keeps the
 * previous version serving.
 *
 * Every rule is evaluated, then a single IllegalStateException lists every
 * failure, so one deploy attempt shows everything that needs fixing. Logging
 * isn't initialised this early, so the message lives in the exception; Spring
 * prints it as the startup failure.
 *
 * R1 (the profile rule) runs everywhere. R2–R11 run only under 'prod'; dev
 * keeps its committed local fallbacks (application-dev.yml).
 *
 * JwtService's own blank/dev-secret check stays as a second net.
 */
public class ProdConfigValidator implements EnvironmentPostProcessor, Ordered {

    static final Set<String> ALLOWED_PROFILES = Set.of("dev", "prod");

    /** Case-insensitive substrings that mark a JWT secret as a placeholder someone forgot to replace. */
    static final List<String> SECRET_PLACEHOLDERS = List.of(
            "changeme", "change-me", "change_me", "replaceme", "replace-me",
            "secret", "placeholder", "example");

    static final int MIN_JWT_SECRET_BYTES = 32;
    static final int MAX_POOL_SIZE = 5;
    static final Set<String> QUIET_LOG_LEVELS = Set.of("INFO", "WARN", "ERROR", "OFF");
    /** require, or anything stricter. A weaker mode (disable/allow/prefer) can silently go plaintext. */
    static final Set<String> SSL_MODES = Set.of("require", "verify-ca", "verify-full");
    static final String GOOGLE_CLIENT_ID_SUFFIX = ".apps.googleusercontent.com";

    /**
     * After ConfigDataEnvironmentPostProcessor (HIGHEST_PRECEDENCE + 10), which
     * is what loads application-prod.yml; nothing here is valid before it.
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        List<String> failures = check(environment);
        if (!failures.isEmpty()) {
            StringBuilder message = new StringBuilder("Refusing to start: ")
                    .append(failures.size())
                    .append(failures.size() == 1 ? " configuration problem:" : " configuration problems:");
            failures.forEach(f -> message.append("\n  - ").append(f));
            throw new IllegalStateException(message.toString());
        }
    }

    /** Every broken rule, in rule order; empty when the environment may start. */
    static List<String> check(Environment env) {
        List<String> failures = new ArrayList<>();

        // R1 — every environment, not only prod
        String[] profiles = env.getActiveProfiles();
        if (profiles.length != 1 || !ALLOWED_PROFILES.contains(profiles[0])) {
            failures.add("R1: exactly one active profile, 'dev' or 'prod', is required (SPRING_PROFILES_ACTIVE); got "
                    + (profiles.length == 0 ? "none" : Arrays.toString(profiles)));
            // Without a single known profile there is no telling which other rules apply.
            return failures;
        }
        if (!"prod".equals(profiles[0])) {
            return failures;
        }

        checkDatabase(env, failures);
        checkJwtSecret(env, failures);
        checkCors(env, failures);

        // R6
        if (isTrue(prop(env, "jobx.crawler.render.enabled")) && !isTrue(prop(env, "jobx.guard.allow-render"))) {
            failures.add("R6: jobx.crawler.render.enabled must be false in prod; Chromium doesn't fit the "
                    + "512 MB instance (JOBX_CRAWLER_RENDER); set jobx.guard.allow-render=true only on a bigger tier");
        }

        // R7
        if (!isTrue(prop(env, "jobx.catalog.curated"))) {
            failures.add("R7: jobx.catalog.curated must be true during the beta (JOBX_CATALOG_CURATED)");
        }

        // R8
        String pool = prop(env, "spring.datasource.hikari.maximum-pool-size");
        Integer poolSize = parseInt(pool);
        if (poolSize == null || poolSize < 1 || poolSize > MAX_POOL_SIZE) {
            failures.add("R8: spring.datasource.hikari.maximum-pool-size must be 1–" + MAX_POOL_SIZE
                    + " (Supabase Free session pooler); got " + describe(pool));
        }

        // R9
        String level = prop(env, "logging.level.com.jobx");
        if (level == null || !QUIET_LOG_LEVELS.contains(level.trim().toUpperCase(Locale.ROOT))) {
            failures.add("R9: logging.level.com.jobx must be INFO, WARN, ERROR or OFF in prod; got " + describe(level));
        }

        // R10
        String exposure = prop(env, "management.endpoints.web.exposure.include");
        if (exposure == null || !"health".equals(exposure.trim())) {
            failures.add("R10: management.endpoints.web.exposure.include must be exactly 'health'; got "
                    + describe(exposure));
        }
        String details = prop(env, "management.endpoint.health.show-details");
        if (details == null || !"never".equalsIgnoreCase(details.trim())) {
            failures.add("R10: management.endpoint.health.show-details must be 'never'; got " + describe(details));
        }

        // R11 — Google-only sign-in (new-features-plan.md §1.2): without a
        // client id nobody can sign in at all.
        String googleClientId = prop(env, "jobx.auth.google.client-id");
        if (isBlank(googleClientId)) {
            failures.add("R11: Google OAuth client id is not set (JOBX_GOOGLE_CLIENT_ID)");
        } else if (!googleClientId.trim().endsWith(GOOGLE_CLIENT_ID_SUFFIX)) {
            failures.add("R11: Google OAuth client id must end with " + GOOGLE_CLIENT_ID_SUFFIX
                    + " (JOBX_GOOGLE_CLIENT_ID)");
        }

        return failures;
    }

    /** R2, R3 */
    private static void checkDatabase(Environment env, List<String> failures) {
        String url = prop(env, "spring.datasource.url");
        if (isBlank(url)) {
            failures.add("R2: database URL is not set (JOBX_DB_URL)");
        } else if (!url.startsWith("jdbc:postgresql://")) {
            failures.add("R2: database URL must start with jdbc:postgresql:// (JOBX_DB_URL)");
        } else {
            if (isLocalHost(jdbcHost(url))) {
                failures.add("R2: database URL points at a local host (JOBX_DB_URL)");
            }
            String sslMode = queryParam(url, "sslmode");
            if (sslMode == null || !SSL_MODES.contains(sslMode)) {
                failures.add("R2: database URL must include sslmode=require (JOBX_DB_URL)");
            }
        }

        if (isBlank(prop(env, "spring.datasource.username"))) {
            failures.add("R3: database username is not set (JOBX_DB_USERNAME)");
        }
        String password = prop(env, "spring.datasource.password");
        if (isBlank(password)) {
            failures.add("R3: database password is not set (JOBX_DB_PASSWORD)");
        } else if ("jobx".equals(password)) {
            failures.add("R3: database password is the local dev default (JOBX_DB_PASSWORD)");
        }
    }

    /** R4 — never echoes the secret itself. */
    private static void checkJwtSecret(Environment env, List<String> failures) {
        String secret = prop(env, "jobx.jwt.secret");
        if (isBlank(secret)) {
            failures.add("R4: JWT secret is not set (JOBX_JWT_SECRET)");
            return;
        }
        if (JwtService.DEV_ONLY_SECRET.equals(secret)) {
            failures.add("R4: JWT secret is the committed dev secret (JOBX_JWT_SECRET)");
            return;
        }
        if (secret.getBytes(StandardCharsets.UTF_8).length < MIN_JWT_SECRET_BYTES) {
            failures.add("R4: JWT secret must be at least " + MIN_JWT_SECRET_BYTES
                    + " bytes (JOBX_JWT_SECRET; use `openssl rand -base64 48`)");
        }
        String lower = secret.toLowerCase(Locale.ROOT);
        for (String placeholder : SECRET_PLACEHOLDERS) {
            if (lower.contains(placeholder)) {
                failures.add("R4: JWT secret looks like a placeholder (contains '" + placeholder
                        + "') (JOBX_JWT_SECRET)");
                return;
            }
        }
    }

    /** R5 */
    private static void checkCors(Environment env, List<String> failures) {
        String raw = prop(env, "jobx.cors.allowed-origins");
        List<String> origins = raw == null ? List.of() : Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        if (origins.isEmpty()) {
            failures.add("R5: CORS origin list is empty (JOBX_CORS_ORIGINS)");
            return;
        }
        for (String origin : origins) {
            if (origin.contains("*")) {
                failures.add("R5: CORS origin '" + origin + "' is a wildcard (JOBX_CORS_ORIGINS)");
            } else if (!origin.startsWith("https://")) {
                failures.add("R5: CORS origin '" + origin + "' must be https:// (JOBX_CORS_ORIGINS)");
            } else if (isLocalHost(urlHost(origin.substring("https://".length())))) {
                failures.add("R5: CORS origin '" + origin + "' is a local host (JOBX_CORS_ORIGINS)");
            }
        }
    }

    // ---- helpers ----

    /**
     * The resolved value, or null when it is unset or refers to an env var that
     * isn't set (e.g. ${JOBX_DB_URL} with no JOBX_DB_URL) — that has to be one
     * failure line among the others, not an exception that hides them.
     */
    private static String prop(Environment env, String key) {
        try {
            return env.getProperty(key);
        } catch (IllegalArgumentException unresolvedPlaceholder) {
            return null;
        }
    }

    /** Host of a jdbc:postgresql:// URL (the first host, if several are listed). */
    static String jdbcHost(String url) {
        return urlHost(url.substring("jdbc:postgresql://".length()));
    }

    /** Host part of "host[:port][/path][?query]", IPv6 brackets kept. */
    private static String urlHost(String rest) {
        if (rest.startsWith("[")) {
            int close = rest.indexOf(']');
            return close < 0 ? rest : rest.substring(0, close + 1);
        }
        int end = rest.length();
        for (char stop : new char[]{':', '/', '?', ','}) {
            int i = rest.indexOf(stop);
            if (i >= 0 && i < end) {
                end = i;
            }
        }
        return rest.substring(0, end);
    }

    private static boolean isLocalHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return h.isEmpty() || h.equals("localhost") || h.equals("127.0.0.1") || h.equals("[::1]");
    }

    private static String queryParam(String url, String name) {
        int q = url.indexOf('?');
        if (q < 0) {
            return null;
        }
        for (String pair : url.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equalsIgnoreCase(name)) {
                return pair.substring(eq + 1).toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static boolean isTrue(String value) {
        return value != null && Boolean.parseBoolean(value.trim());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static Integer parseInt(String value) {
        try {
            return value == null ? null : Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String describe(String value) {
        return value == null ? "unset" : "'" + value + "'";
    }
}
