package io.dispatch.api;

import io.dispatch.DispatchSettings;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.MDC;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpMethod.GET;

@Configuration(proxyBeanMethods = false)
class ApiSecurity {
    private static final long SESSION_LIFETIME_MS = 8L * 60 * 60 * 1000;

    @Bean
    @Profile("!api")
    SecurityFilterChain processingSecurity(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(rules -> rules
                .requestMatchers("/actuator/health/**", "/actuator/prometheus").permitAll().anyRequest().denyAll()).build();
    }

    @Bean
    @Profile("api")
    PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    @Bean
    @Profile("api")
    SecurityFilterChain webSecurity(HttpSecurity http, StringRedisTemplate redis, JdbcTemplate db,
                                    @Qualifier("corsConfigurationSource") CorsConfigurationSource cors,
                                    @Value("${WRITE_RATE_LIMIT:1200}") int writeLimit,
                                    @Value("${server.servlet.session.cookie.secure:true}") boolean secureCookies) throws Exception {
        var csrf = new DispatchCsrfTokens(secureCookies);
        return http
                .addFilterBefore(new RequestGuard(redis, writeLimit), CsrfFilter.class)
                .cors(config -> config.configurationSource(cors))
                .csrf(config -> config.csrfTokenRepository(csrf))
                .authorizeHttpRequests(rules -> rules
                    .requestMatchers("/actuator/health/**", "/actuator/prometheus", "/api/v1/auth/csrf", "/api/v1/auth/login").permitAll()
                    .requestMatchers("/api/v1/workers/**").hasAnyRole("ADMIN", "DEVELOPER", "VIEWER")
                    .requestMatchers(GET, "/api/v1/**", "/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**").authenticated()
                    .requestMatchers("/api/v1/auth/logout").authenticated()
                    .requestMatchers("/api/v1/**").hasAnyRole("ADMIN", "DEVELOPER")
                    .anyRequest().denyAll())
                .formLogin(login -> login.loginProcessingUrl("/api/v1/auth/login")
                    .successHandler((request, response, auth) -> {
                        audit(db, auth.getName(), "LOGIN_SUCCEEDED");
                        response.setStatus(204);
                    })
                    .failureHandler((request, response, failure) -> {
                        audit(db, null, "LOGIN_REJECTED");
                        problem(response, 401, "Invalid credentials");
                    }))
                .logout(logout -> logout.logoutUrl("/api/v1/auth/logout")
                    .logoutSuccessHandler((request, response, auth) -> {
                        audit(db, auth == null ? null : auth.getName(), "LOGOUT");
                        response.setStatus(204);
                    }))
                .requestCache(cache -> cache.disable())
                .headers(headers -> headers.contentSecurityPolicy(csp -> csp
                        .policyDirectives("default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'")))
                .exceptionHandling(errors -> errors
                    .authenticationEntryPoint((request, response, e) -> problem(response, 401, "Sign in to continue"))
                    .accessDeniedHandler((request, response, e) -> problem(response, 403, "Access denied or CSRF token invalid")))
                .build();
    }

    @Bean
    @Profile("api")
    CorsConfigurationSource corsConfigurationSource(DispatchSettings settings) {
        var source = new UrlBasedCorsConfigurationSource();
        if (!settings.origin().isBlank()) {
            URI origin = URI.create(settings.origin());
            if (!("https".equals(origin.getScheme()) || "http".equals(origin.getScheme()))
                    || origin.getHost() == null || origin.getRawUserInfo() != null || !origin.getRawPath().isEmpty()
                    || origin.getRawQuery() != null || origin.getRawFragment() != null) {
                throw new IllegalArgumentException("APP_ORIGIN must be one exact HTTP(S) origin");
            }
            var cors = new CorsConfiguration();
            cors.setAllowedOrigins(List.of(settings.origin()));
            cors.setAllowCredentials(true);
            cors.setAllowedMethods(List.of("GET", "POST", "PATCH", "OPTIONS"));
            cors.setAllowedHeaders(List.of("Content-Type", "Idempotency-Key", "X-CSRF-TOKEN", "X-Correlation-ID"));
            cors.setExposedHeaders(List.of("Location", "X-Correlation-ID"));
            source.registerCorsConfiguration("/api/**", cors);
        }
        return source;
    }

    @Bean
    @Profile("api")
    FilterRegistrationBean<OncePerRequestFilter> correlationFilter() {
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws IOException, ServletException {
                String supplied = request.getHeader("X-Correlation-ID");
                String id = supplied != null && supplied.matches("[A-Za-z0-9_-]{1,64}") ? supplied : UUID.randomUUID().toString();
                response.setHeader("X-Correlation-ID", id);
                try (var ignored = MDC.putCloseable("correlationId", id)) {
                    chain.doFilter(request, response);
                }
            }
        });
        registration.setOrder(-110);
        return registration;
    }

    static boolean sessionExpired(HttpSession session) {
        try {
            return System.currentTimeMillis() - session.getCreationTime() >= SESSION_LIFETIME_MS;
        } catch (IllegalStateException e) {
            return true;
        }
    }

    static void problem(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"status\":" + status + ",\"detail\":\"" + message + "\"}");
    }

    private static void audit(JdbcTemplate db, String user, String action) {
        db.update("insert into audit_events(actor,action,correlation_id) values (?,?,?)", user, action, MDC.get("correlationId"));
    }

    private static final class DispatchCsrfTokens implements CsrfTokenRepository {
        private final CookieCsrfTokenRepository anonymous = new CookieCsrfTokenRepository();
        private final HttpSessionCsrfTokenRepository authenticated = new HttpSessionCsrfTokenRepository();

        DispatchCsrfTokens(boolean secure) {
            anonymous.setHeaderName("X-CSRF-TOKEN");
            anonymous.setCookieName(secure ? "__Host-dispatch-csrf" : "dispatch-csrf");
            anonymous.setCookieCustomizer(cookie -> cookie.path("/").httpOnly(true).secure(secure).sameSite("Strict"));
        }

        @Override
        public CsrfToken generateToken(HttpServletRequest request) {
            return forRequest().generateToken(request);
        }

        @Override
        public CsrfToken loadToken(HttpServletRequest request) {
            return forRequest().loadToken(request);
        }

        @Override
        public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
            if (token == null) {
                anonymous.saveToken(null, request, response);
                authenticated.saveToken(null, request, response);
            } else {
                forRequest().saveToken(token, request, response);
            }
        }

        private CsrfTokenRepository forRequest() {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            return auth != null && auth.isAuthenticated()
                    && !(auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)
                    ? authenticated : anonymous;
        }
    }

    private static final class RequestGuard extends OncePerRequestFilter {
        private static final DefaultRedisScript<Long> LIMIT = new DefaultRedisScript<>("""
                local count = redis.call('INCR', KEYS[1])
                if count == 1 then redis.call('EXPIRE', KEYS[1], 60) end
                return count
                """, Long.class);
        private final StringRedisTemplate redis;

        private final int writeLimit;

        RequestGuard(StringRedisTemplate redis, int writeLimit) {
            if (writeLimit < 1 || writeLimit > 100000) throw new IllegalArgumentException("Invalid write rate limit");
            this.redis = redis;
            this.writeLimit = writeLimit;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            var session = request.getSession(false);
            if (session != null && sessionExpired(session)) {
                try {
                    session.invalidate();
                } catch (IllegalStateException ignored) {
                    // A concurrent logout may already have invalidated it.
                }
                problem(response, 401, "Session expired");
                return;
            }
            String path = request.getServletPath();
            if (path.startsWith("/api/") && ("POST".equals(request.getMethod()) || "PATCH".equals(request.getMethod()))) {
                boolean login = path.equals("/api/v1/auth/login");
                long length = request.getContentLengthLong();
                if (length > (login ? 4096 : 262_144)) {
                    problem(response, 413, "Request body exceeds size limit");
                    return;
                }
                if (length < 0 && (request.getContentType() != null || request.getHeader("Transfer-Encoding") != null)) {
                    problem(response, 411, "Content-Length is required");
                    return;
                }
                var authentication = SecurityContextHolder.getContext().getAuthentication();
                String subject = login || authentication == null ? request.getRemoteAddr() : authentication.getName();
                long maximum = login ? 12 : writeLimit;
                try {
                    var count = redis.execute(LIMIT, List.of("dispatch:rate:" + (login ? "login:" : "write:") + subject));
                    if (count == null || count > maximum) {
                        response.setHeader("Retry-After", "60");
                        problem(response, 429, "Request rate exceeded");
                        return;
                    }
                } catch (DataAccessException e) {
                    problem(response, 503, "Request accounting is temporarily unavailable");
                    return;
                }
            }
            chain.doFilter(request, response);
        }
    }
}
