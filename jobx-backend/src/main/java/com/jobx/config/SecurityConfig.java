package com.jobx.config;

import com.jobx.security.JwtAuthenticationFilter;
import com.jobx.security.RateLimitFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final RateLimitFilter rateLimitFilter;

    @Value("${jobx.cors.allowed-origins}")
    private List<String> allowedOrigins;

    /**
     * The Angular dashboard is served from its own origin (ng serve on :4200 in
     * dev, a static host in prod), so every API call is cross-origin and dies at
     * the browser without this. Origins are an explicit allow-list from
     * jobx.cors.allowed-origins — never "*", and never reflected from the
     * request's Origin header.
     *
     * allowCredentials stays false on purpose: auth is a Bearer token the app
     * attaches by hand, so no cookies need to cross origins.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);   // cache preflights for an hour

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        // /auth/** is POST /auth/google (sign-in) and /auth/logout, which
        // handles an anonymous caller itself. Keeping the whole prefix open is
        // also what makes the removed /auth/register and /auth/login answer 404
        // instead of the anonymous unknown-path 401.
        //
        // /error must stay open too: a ResponseStatusException (e.g. 409 on
        // an email clash) triggers an internal forward to /error, and
        // without this, AuthorizationFilter denies that forward for anonymous
        // callers and the entry point below overwrites the real status/body
        // with a generic 401. (GlobalExceptionHandler now catches most of these
        // before the forward happens, but keep the net.)
        //
        // /dev/** is deliberately NOT here (security audit #1): DevController
        // only exists under the 'dev' profile, and even there it needs an
        // ADMIN token (below), so a server accidentally started as 'dev' still
        // can't be driven by anonymous callers or ordinary users.
        String[] open = {"/auth/**", "/error"};
        // Operator routes. ROLE_ADMIN comes from users.role (JwtAuthenticationFilter
        // re-reads it on every request), and nothing in the app can set that
        // column — the first admin is promoted by SQL only.
        String[] adminOnly = {"/admin/**", "/dev/**"};

        http
                .csrf(AbstractHttpConfigurer::disable)
                // Picks up the corsConfigurationSource bean above. Security's CorsFilter
                // sits ahead of authorization, so preflights answer without a token.
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(open).permitAll()
                        .requestMatchers(adminOnly).hasRole("ADMIN")
                        // Render's health check and the keep-alive pinger are
                        // anonymous. Only the status is exposed (show-details:
                        // never in prod, enforced by ProdConfigValidator R10).
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, ex) -> {
                            response.setStatus(401);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            // Same shape as ApiError — keep in sync with GlobalExceptionHandler
                            response.getWriter().write(
                                    "{\"status\":401,\"code\":\"unauthorized\",\"detail\":\"authentication required\"}");
                        })
                        // Signed in, but not allowed (a USER on /admin/**). Same
                        // ApiError shape; the slug is the status name, the rule
                        // GlobalExceptionHandler uses for every other status.
                        .accessDeniedHandler((request, response, ex) -> {
                            response.setStatus(403);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.getWriter().write(
                                    "{\"status\":403,\"code\":\"forbidden\",\"detail\":\"admin role required\"}");
                        })
                )
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                // Rate limiter runs before JWT parsing — auth endpoints are anonymous
                .addFilterBefore(rateLimitFilter, JwtAuthenticationFilter.class);
        return http.build();
    }
}
