package com.jobx.config;

import com.jobx.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ProdConfigValidator rules R1–R11 (production-deployment.md §3), against a
 * MockEnvironment — no Spring context, same as the rest of the suite.
 */
class ProdConfigValidatorTest {

    private static final String GOOD_SECRET = "q8Yz3vN1rT6wK0pL5mA9xC2bF7hJ4dG1sE8uR3oI6yW0";

    /** A complete, valid prod environment; each test breaks one thing. */
    private static MockEnvironment prod() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.setProperty("spring.datasource.url",
                "jdbc:postgresql://aws-0-ap-southeast-1.pooler.supabase.com:5432/postgres?sslmode=require");
        env.setProperty("spring.datasource.username", "postgres.abcdefgh");
        env.setProperty("spring.datasource.password", "a-long-random-db-password");
        env.setProperty("jobx.jwt.secret", GOOD_SECRET);
        env.setProperty("jobx.cors.allowed-origins", "https://jobx.vercel.app");
        env.setProperty("jobx.crawler.render.enabled", "false");
        env.setProperty("jobx.catalog.curated", "true");
        env.setProperty("spring.datasource.hikari.maximum-pool-size", "5");
        env.setProperty("logging.level.com.jobx", "INFO");
        env.setProperty("management.endpoints.web.exposure.include", "health");
        env.setProperty("management.endpoint.health.show-details", "never");
        env.setProperty("jobx.auth.google.client-id", "123456789-abc.apps.googleusercontent.com");
        return env;
    }

    private static List<String> check(MockEnvironment env) {
        return ProdConfigValidator.check(env);
    }

    /** Exactly one failure, and it is the named rule. */
    private static void assertOnly(String rule, MockEnvironment env) {
        List<String> failures = check(env);
        assertEquals(1, failures.size(), () -> "expected only " + rule + ", got " + failures);
        assertTrue(failures.get(0).startsWith(rule + ":"), failures::toString);
    }

    @Test
    void validProdEnvironmentPasses() {
        assertEquals(List.of(), check(prod()));
        assertDoesNotThrow(() -> new ProdConfigValidator().postProcessEnvironment(prod(), null));
    }

    // ---- R1 ----

    @Test
    void r1NoProfileRefuses() {
        MockEnvironment env = prod();
        env.setActiveProfiles();
        assertOnly("R1", env);
    }

    @Test
    void r1TwoProfilesRefuse() {
        MockEnvironment env = prod();
        env.setActiveProfiles("dev", "prod");
        assertOnly("R1", env);
    }

    @Test
    void r1UnknownProfileRefuses() {
        MockEnvironment env = prod();
        env.setActiveProfiles("staging");
        assertOnly("R1", env);
    }

    @Test
    void devRunsOnlyR1() {
        // dev keeps its local fallbacks: nothing below R1 applies
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        env.setProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/jobx");
        env.setProperty("spring.datasource.password", "jobx");
        env.setProperty("jobx.jwt.secret", JwtService.DEV_ONLY_SECRET);
        env.setProperty("logging.level.com.jobx", "DEBUG");
        assertEquals(List.of(), check(env));
    }

    // ---- R2 ----

    @Test
    void r2MissingUrlRefuses() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.url", "");
        assertOnly("R2", env);
    }

    @Test
    void r2UnresolvedEnvVarIsReportedNotThrown() {
        // application.yml says url: ${JOBX_DB_URL}; with the env var unset the
        // lookup throws, which must become one failure line among the rest.
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.url", "${JOBX_DB_URL}");
        assertOnly("R2", env);
    }

    @Test
    void r2NonPostgresUrlRefuses() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.url", "jdbc:mysql://db.example.com/jobx?sslmode=require");
        assertOnly("R2", env);
    }

    @Test
    void r2LocalhostRefuses() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.url", "jdbc:postgresql://localhost:5432/jobx?sslmode=require");
        assertOnly("R2", env);
        env.setProperty("spring.datasource.url", "jdbc:postgresql://127.0.0.1/jobx?sslmode=require");
        assertOnly("R2", env);
    }

    @Test
    void r2MissingOrWeakSslModeRefuses() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.url", "jdbc:postgresql://db.example.com:5432/postgres");
        assertOnly("R2", env);
        env.setProperty("spring.datasource.url", "jdbc:postgresql://db.example.com:5432/postgres?sslmode=prefer");
        assertOnly("R2", env);
    }

    @Test
    void r2StricterSslModeIsAccepted() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.url",
                "jdbc:postgresql://db.example.com:5432/postgres?ApplicationName=jobx&sslmode=verify-full");
        assertEquals(List.of(), check(env));
    }

    // ---- R3 ----

    @Test
    void r3BlankUsernameRefuses() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.username", " ");
        assertOnly("R3", env);
    }

    @Test
    void r3DevPasswordRefuses() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.password", "jobx");
        assertOnly("R3", env);
    }

    // ---- R4 ----

    @Test
    void r4ShortSecretRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.jwt.secret", "q8Yz3vN1rT6wK0pL");
        assertOnly("R4", env);
    }

    @Test
    void r4DevSecretRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.jwt.secret", JwtService.DEV_ONLY_SECRET);
        assertOnly("R4", env);
    }

    @Test
    void r4PlaceholderSecretRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.jwt.secret", "Your-Secret-Goes-Here-Make-It-Long-Enough-0123");
        assertOnly("R4", env);
        env.setProperty("jobx.jwt.secret", "CHANGEME-CHANGEME-CHANGEME-CHANGEME-1234");
        assertOnly("R4", env);
    }

    @Test
    void r4NeverEchoesTheSecret() {
        MockEnvironment env = prod();
        env.setProperty("jobx.jwt.secret", "tooshort");
        assertFalse(check(env).get(0).contains("tooshort"));
    }

    // ---- R5 ----

    @Test
    void r5EmptyOriginsRefuse() {
        MockEnvironment env = prod();
        env.setProperty("jobx.cors.allowed-origins", " , ");
        assertOnly("R5", env);
    }

    @Test
    void r5HttpOriginRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.cors.allowed-origins", "https://jobx.vercel.app,http://jobx.example.com");
        assertOnly("R5", env);
    }

    @Test
    void r5WildcardRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.cors.allowed-origins", "https://*.vercel.app");
        assertOnly("R5", env);
    }

    @Test
    void r5LocalhostRefuses() {
        MockEnvironment env = prod();
        // also the application.yml default when JOBX_CORS_ORIGINS is unset
        env.setProperty("jobx.cors.allowed-origins", "http://localhost:4200");
        assertOnly("R5", env);
        env.setProperty("jobx.cors.allowed-origins", "https://localhost:4200");
        assertOnly("R5", env);
    }

    // ---- R6–R10 ----

    @Test
    void r6RenderingOnRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.crawler.render.enabled", "true");
        assertOnly("R6", env);
    }

    @Test
    void r6OverrideAllowsRendering() {
        MockEnvironment env = prod();
        env.setProperty("jobx.crawler.render.enabled", "true");
        env.setProperty("jobx.guard.allow-render", "true");
        assertEquals(List.of(), check(env));
    }

    @Test
    void r7OpenCatalogRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.catalog.curated", "false");
        assertOnly("R7", env);
    }

    @Test
    void r8PoolOverFiveRefuses() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.hikari.maximum-pool-size", "10");
        assertOnly("R8", env);
    }

    @Test
    void r8NonNumericPoolSizeRefuses() {
        MockEnvironment env = prod();
        env.setProperty("spring.datasource.hikari.maximum-pool-size", "lots");
        assertOnly("R8", env);
    }

    @Test
    void r9DebugLoggingRefuses() {
        MockEnvironment env = prod();
        env.setProperty("logging.level.com.jobx", "DEBUG");
        assertOnly("R9", env);
    }

    @Test
    void r9LevelIsCaseInsensitive() {
        MockEnvironment env = prod();
        env.setProperty("logging.level.com.jobx", "warn");
        assertEquals(List.of(), check(env));
    }

    @Test
    void r10WiderExposureRefuses() {
        MockEnvironment env = prod();
        env.setProperty("management.endpoints.web.exposure.include", "health,env");
        assertOnly("R10", env);
        env.setProperty("management.endpoints.web.exposure.include", "*");
        assertOnly("R10", env);
    }

    @Test
    void r10HealthDetailsRefuse() {
        MockEnvironment env = prod();
        env.setProperty("management.endpoint.health.show-details", "always");
        assertOnly("R10", env);
    }

    // ---- R11 ----

    @Test
    void r11MissingGoogleClientIdRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.auth.google.client-id", "");
        assertOnly("R11", env);
    }

    @Test
    void r11MalformedGoogleClientIdRefuses() {
        MockEnvironment env = prod();
        env.setProperty("jobx.auth.google.client-id", "GOCSPX-this-is-a-client-secret");
        assertOnly("R11", env);
    }

    @Test
    void r11DoesNotApplyInDev() {
        MockEnvironment env = prod();
        env.setActiveProfiles("dev");
        env.setProperty("jobx.auth.google.client-id", "");
        assertEquals(List.of(), check(env));
    }

    // ---- reporting ----

    @Test
    void everyFailureIsReportedTogether() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.setProperty("spring.datasource.url", "${JOBX_DB_URL}");
        env.setProperty("spring.datasource.username", "${JOBX_DB_USERNAME}");
        env.setProperty("spring.datasource.password", "${JOBX_DB_PASSWORD}");
        env.setProperty("jobx.jwt.secret", "");
        env.setProperty("jobx.cors.allowed-origins", "http://localhost:4200");
        env.setProperty("jobx.crawler.render.enabled", "true");
        env.setProperty("jobx.catalog.curated", "false");
        env.setProperty("spring.datasource.hikari.maximum-pool-size", "10");
        env.setProperty("logging.level.com.jobx", "DEBUG");
        env.setProperty("management.endpoints.web.exposure.include", "*");
        env.setProperty("management.endpoint.health.show-details", "always");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new ProdConfigValidator().postProcessEnvironment(env, null));

        for (String rule : List.of("R2", "R3", "R4", "R5", "R6", "R7", "R8", "R9", "R10", "R11")) {
            assertTrue(e.getMessage().contains("- " + rule + ":"), () -> rule + " missing from:\n" + e.getMessage());
        }
        // username + password for R3, exposure + details for R10, no Google client id for R11
        assertEquals(12, check(env).size());
        assertTrue(e.getMessage().startsWith("Refusing to start: 12 configuration problems:"));
    }

    @Test
    void runsAfterConfigDataIsLoaded() {
        // ConfigDataEnvironmentPostProcessor (which reads application-prod.yml)
        // is HIGHEST_PRECEDENCE + 10; the validator must come after it.
        assertEquals(org.springframework.core.Ordered.LOWEST_PRECEDENCE, new ProdConfigValidator().getOrder());
    }
}
