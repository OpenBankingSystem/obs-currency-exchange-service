package ua.obs.exchange.interfaces.http;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import ua.obs.exchange.application.CustomerAccess;
import ua.obs.exchange.domain.ExchangeProblem;

@Configuration(proxyBeanMethods = false)
class HttpSecurityConfiguration {
    private static final String API = "/api/v1/currency-exchange/";

    @Bean SecurityFilterChain exchangeHttpChain(HttpSecurity http, CustomerAccess access) throws Exception {
        return http.csrf(c -> c.disable()).cors(c -> c.disable()).sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(c -> c.disable()).httpBasic(c -> c.disable()).formLogin(c -> c.disable()).logout(c -> c.disable())
                .authorizeHttpRequests(r -> r.requestMatchers("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .requestMatchers(API + "**").authenticated().anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, failure) -> error(response, 401, "AUTHENTICATION_REQUIRED"))
                        .accessDeniedHandler((request, response, failure) -> error(response, 403, "ACCESS_DENIED")))
                .addFilterBefore(new BearerFilter(access), AnonymousAuthenticationFilter.class).build();
    }

    private static void error(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        if (status == 401) response.setHeader("WWW-Authenticate", "Bearer");
        response.getWriter().write("{\"code\":\"" + code + "\"}");
    }

    private static final class BearerFilter extends OncePerRequestFilter {
        private final CustomerAccess access;
        private BearerFilter(CustomerAccess access) { this.access = access; }

        @Override protected boolean shouldNotFilter(HttpServletRequest request) { return !request.getServletPath().startsWith(API); }

        @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
            response.setHeader("Cache-Control", "no-store");
            var headers = Collections.list(request.getHeaders("Authorization"));
            if (headers.size() != 1 || !headers.getFirst().startsWith("Bearer ")) { error(response, 401, "AUTHENTICATION_REQUIRED"); return; }
            var token = headers.getFirst().substring(7);
            if (token.isBlank() || token.length() > 8192 || token.chars().anyMatch(Character::isWhitespace)) { error(response, 401, "INVALID_ACCESS_TOKEN"); return; }
            try {
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(access.authenticate(token), null, List.of()));
                SecurityContextHolder.setContext(context);
            } catch (ExchangeProblem problem) { error(response, HttpErrors.status(problem.kind()), problem.code()); return; }
            try { chain.doFilter(request, response); } finally { SecurityContextHolder.clearContext(); }
        }
    }
}
