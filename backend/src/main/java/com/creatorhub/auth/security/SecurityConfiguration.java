package com.creatorhub.auth.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfiguration {
    private static final String AUTH = "/api/v1/auth";
    private static final String ADMIN = "/api/v1/admin";
    private static final String MODERATION = "/api/v1/moderation";
    private static final String CASES = MODERATION + "/cases";
    private static final String REPORTS = "/api/v1/reports";
    private static final String USERS = "/api/v1/users";
    private static final String CREATORS = "/api/v1/creators";
    private static final String OWNER_MEDIA = CREATORS + "/me/media";
    private static final String MONETIZATION = CREATORS + "/me/monetization";
    private static final String STRIPE_CONNECT_WEBHOOK = "/api/v1/webhooks/stripe/connect";
    private static final String STRIPE_PLATFORM_WEBHOOK = "/api/v1/webhooks/stripe/platform";
    private static final String CHECKOUT = "/api/v1/billing/checkout/sessions";
    private static final String POST_MEDIA = CREATORS + "/{creatorSlug}/posts/{postSlug}/media/{attachmentId}";
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder decoder, AccessIdentity identity,
                                            AuthSettings settings, ObjectMapper json) throws Exception {
        var csrf = new CookieCsrfTokenRepository();
        csrf.setCookieName("CH-API-XSRF");
        csrf.setCookieCustomizer(cookie -> cookie.path("/api").httpOnly(true)
                .sameSite("Lax").secure(settings.secureCookies()));

        var entryPoint = (org.springframework.security.web.AuthenticationEntryPoint) (request, response, error) -> {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            writeProblem(response, json, 401, "Unauthorized", "invalid_session", "A valid session is required.");
        };
        var denied = (org.springframework.security.web.access.AccessDeniedHandler) (request, response, error) -> {
            if (error instanceof CsrfException) {
                writeProblem(response, json, 403, "Forbidden", "csrf_invalid", "Refresh the request security token and try again.");
            } else {
                writeProblem(response, json, 403, "Forbidden", "access_denied", "Access to this resource is denied.");
            }
        };

        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .csrf(config -> config.csrfTokenRepository(csrf)
                        .withObjectPostProcessor(new ObjectPostProcessor<CsrfFilter>() {
                            @Override
                            public <F extends CsrfFilter> F postProcess(F filter) {
                                // The resource-server default skips CSRF when a bearer header is present.
                                // The exact Stripe POST authenticates independently with a signed body.
                                filter.setRequireCsrfProtectionMatcher(request ->
                                        CsrfFilter.DEFAULT_CSRF_MATCHER.matches(request) && !stripeWebhook(request));
                                return filter;
                            }
                        }))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(entryPoint).accessDeniedHandler(denied))
                .oauth2ResourceServer(resource -> resource.authenticationEntryPoint(entryPoint).accessDeniedHandler(denied)
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(identity)))
                .headers(headers -> headers
                        .referrerPolicy(policy -> policy.policy(ReferrerPolicy.NO_REFERRER))
                        .frameOptions(frame -> frame.deny())
                        .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'")))
                .addFilterBefore(new TrustedOriginFilter(settings.frontendUrl().toString(), json), CsrfFilter.class)
                .addFilterBefore(new MediaUploadLimitFilter(json), CsrfFilter.class)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/api/health", AUTH + "/csrf").permitAll()
                        .requestMatchers(SecurityConfiguration::stripeWebhook).permitAll()
                        .requestMatchers(HttpMethod.POST, AUTH + "/register", AUTH + "/login", AUTH + "/verify-email",
                                AUTH + "/resend-verification", AUTH + "/forgot-password", AUTH + "/reset-password",
                                AUTH + "/refresh", AUTH + "/logout").permitAll()
                        .requestMatchers(HttpMethod.GET, AUTH + "/me", AUTH + "/sessions").authenticated()
                        .requestMatchers(HttpMethod.DELETE, AUTH + "/sessions/*").authenticated()
                        .requestMatchers(HttpMethod.POST, AUTH + "/logout-all", AUTH + "/change-password").authenticated()
                        .requestMatchers(HttpMethod.GET, USERS + "/me").authenticated()
                        .requestMatchers(HttpMethod.GET, USERS + "/me/notifications", USERS + "/me/notifications/unread-count",
                                USERS + "/me/notification-preferences").authenticated()
                        .requestMatchers(HttpMethod.PATCH, USERS + "/me/notifications/*/read",
                                USERS + "/me/notifications/*/unread", USERS + "/me/notification-preferences").authenticated()
                        .requestMatchers(HttpMethod.POST, USERS + "/me/notifications/read-all").authenticated()
                        .requestMatchers(HttpMethod.GET, USERS + "/me/bookmarks").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/posts/engagement", "/api/v1/posts/*/comments",
                                "/api/v1/posts/*/comments/*/replies").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/posts/*/comments").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/comments/*").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/posts/*/like", "/api/v1/posts/*/bookmark",
                                "/api/v1/comments/*/like").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/posts/*/like", "/api/v1/posts/*/bookmark",
                                "/api/v1/comments/*", "/api/v1/comments/*/like").authenticated()
                        .requestMatchers(HttpMethod.GET, USERS + "/me/payments", USERS + "/me/payments/*",
                                USERS + "/me/memberships", USERS + "/me/memberships/*",
                                USERS + "/me/memberships/*/invoices", CHECKOUT + "/*").authenticated()
                        .requestMatchers(HttpMethod.POST, USERS + "/me/memberships/*/cancel", USERS + "/me/memberships/*/resume",
                                USERS + "/me/memberships/*/refresh", USERS + "/me/billing/portal-session").authenticated()
                        .requestMatchers(HttpMethod.POST, CHECKOUT, CHECKOUT + "/*/refresh", CHECKOUT + "/*/expire",
                                CHECKOUT + "/*/resume").authenticated()
                        .requestMatchers(HttpMethod.GET, USERS + "/me/following", CREATORS + "/me/onboarding-status").authenticated()
                        .requestMatchers(HttpMethod.POST, CREATORS + "/onboarding").authenticated()
                        .requestMatchers(HttpMethod.GET, OWNER_MEDIA + "/*/content", OWNER_MEDIA + "/*/thumbnail",
                                POST_MEDIA + "/content", POST_MEDIA + "/thumbnail", POST_MEDIA + "/access").permitAll()
                        .requestMatchers(HttpMethod.HEAD, OWNER_MEDIA + "/*/content", OWNER_MEDIA + "/*/thumbnail",
                                POST_MEDIA + "/content", POST_MEDIA + "/thumbnail").permitAll()
                        .requestMatchers(OWNER_MEDIA, OWNER_MEDIA + "/**").hasRole("CREATOR")
                        .requestMatchers(CREATORS + "/me/tiers", CREATORS + "/me/tiers/**").hasRole("CREATOR")
                        .requestMatchers(CREATORS + "/me/posts", CREATORS + "/me/posts/**").hasRole("CREATOR")
                        .requestMatchers(HttpMethod.GET, CREATORS + "/me/analytics/overview", CREATORS + "/me/analytics/export").hasRole("CREATOR")
                        .requestMatchers(HttpMethod.GET, MONETIZATION).hasRole("CREATOR")
                        .requestMatchers(HttpMethod.POST, MONETIZATION + "/connect", MONETIZATION + "/onboarding-link",
                                MONETIZATION + "/refresh", MONETIZATION + "/dashboard-link").hasRole("CREATOR")
                        .requestMatchers(HttpMethod.GET, CREATORS + "/me", CREATORS + "/me/overview").hasRole("CREATOR")
                        .requestMatchers(HttpMethod.PATCH, CREATORS + "/me").hasRole("CREATOR")
                        .requestMatchers(HttpMethod.POST, CREATORS + "/me/publish", CREATORS + "/me/unpublish",
                                CREATORS + "/me/avatar", CREATORS + "/me/cover").hasRole("CREATOR")
                        .requestMatchers(HttpMethod.DELETE, CREATORS + "/me/avatar", CREATORS + "/me/cover").hasRole("CREATOR")
                        .requestMatchers(HttpMethod.PUT, CREATORS + "/{slug}/follow").authenticated()
                        .requestMatchers(HttpMethod.DELETE, CREATORS + "/{slug}/follow").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/feed/following").authenticated()
                        .requestMatchers(HttpMethod.GET, CREATORS, CREATORS + "/categories", CREATORS + "/{slug}", CREATORS + "/{slug}/tiers",
                                CREATORS + "/{creatorSlug}/posts", CREATORS + "/{creatorSlug}/posts/{postSlug}",
                                CREATORS + "/media/{mediaId}").permitAll()
                        .requestMatchers(HttpMethod.PATCH, USERS + "/me/profile").authenticated()
                        .requestMatchers(HttpMethod.POST, USERS + "/me/deactivate", USERS + "/me/avatar",
                                USERS + "/me/cover").authenticated()
                        .requestMatchers(HttpMethod.DELETE, USERS + "/me/avatar", USERS + "/me/cover").authenticated()
                        .requestMatchers(HttpMethod.GET, USERS + "/search", USERS + "/{username}",
                                USERS + "/by-username/{username}", USERS + "/media/{mediaId}").permitAll()
                        .requestMatchers(HttpMethod.GET, ADMIN + "/overview", ADMIN + "/users", ADMIN + "/users/*",
                                ADMIN + "/users/*/roles", ADMIN + "/audit-logs", ADMIN + "/financial-overview").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, ADMIN + "/users/*/roles").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, ADMIN + "/users/*/suspend", ADMIN + "/users/*/ban",
                                ADMIN + "/users/*/restore").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, MODERATION + "/users", MODERATION + "/users/*").hasRole("MODERATOR")
                        .requestMatchers(HttpMethod.POST, MODERATION + "/users/*/suspend").hasRole("MODERATOR")
                        .requestMatchers(HttpMethod.GET, REPORTS).authenticated()
                        .requestMatchers(HttpMethod.POST, REPORTS).authenticated()
                        .requestMatchers(HttpMethod.GET, CASES, CASES + "/*").hasRole("MODERATOR")
                        .requestMatchers(HttpMethod.POST, CASES + "/*/assign", CASES + "/*/resolve",
                                CASES + "/*/dismiss", CASES + "/*/restore").hasRole("MODERATOR")
                        .anyRequest().denyAll())
                .build();
    }

    @Bean
    static RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.fromHierarchy("ROLE_ADMIN > ROLE_MODERATOR\nROLE_MODERATOR > ROLE_USER\nROLE_CREATOR > ROLE_USER");
    }

    private static boolean stripeWebhook(HttpServletRequest request) {
        return "POST".equals(request.getMethod())
                && ((request.getContextPath() + STRIPE_CONNECT_WEBHOOK).equals(request.getRequestURI())
                || (request.getContextPath() + STRIPE_PLATFORM_WEBHOOK).equals(request.getRequestURI()));
    }

    private static void writeProblem(HttpServletResponse response, ObjectMapper json, int status, String title,
                                     String code, String detail) throws IOException {
        response.setStatus(status);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), Map.of("type", "about:blank", "title", title,
                "status", status, "code", code, "detail", detail));
    }

    private static final class MediaUploadLimitFilter extends OncePerRequestFilter {
        private final Semaphore uploads = new Semaphore(3);
        private final ObjectMapper json;

        private MediaUploadLimitFilter(ObjectMapper json) {
            this.json = json;
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            return !"POST".equals(request.getMethod())
                    || !(request.getContextPath() + OWNER_MEDIA).equals(request.getRequestURI());
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (!uploads.tryAcquire()) {
                response.setHeader(HttpHeaders.RETRY_AFTER, "2");
                writeProblem(response, json, 429, "Too Many Requests", "media_busy",
                        "Too many uploads are active. Try again shortly.");
                return;
            }
            try {
                chain.doFilter(request, response);
            } finally {
                uploads.release();
            }
        }
    }

    private static final class TrustedOriginFilter extends OncePerRequestFilter {
        private final String origin;
        private final ObjectMapper json;

        private TrustedOriginFilter(String origin, ObjectMapper json) {
            this.origin = origin;
            this.json = json;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String supplied = request.getHeader(HttpHeaders.ORIGIN);
            if (!SAFE.contains(request.getMethod()) && supplied != null && !origin.equals(supplied)) {
                writeProblem(response, json, 403, "Forbidden", "access_denied", "This request origin is not allowed.");
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
