package com.example.elibrary.shared;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, Clock clock,
            @Value("${elibrary.rate-limit.requests-per-minute}") int requestsPerMinute) throws Exception {
        return http
                // Bearer tokens only, no cookies or sessions, so there is nothing for CSRF to ride on.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/api/v1/books/**", "/api/v1/journals/**",
                                "/api/v1/availability").permitAll()
                        .requestMatchers("/actuator/health/**", "/v3/api-docs/**", "/swagger-ui/**",
                                "/swagger-ui.html", "/error").permitAll()
                        .anyRequest().authenticated())
                // The bearer handlers set the status and the WWW-Authenticate header, which clients and proxies rely on;
                // the body is added so a 401 or 403 looks like every other error.
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults())
                        .authenticationEntryPoint((request, response, exception) -> {
                            new BearerTokenAuthenticationEntryPoint().commence(request, response, exception);
                            ProblemJson.write(response, ErrorCode.UNAUTHORIZED);
                        })
                        .accessDeniedHandler((request, response, exception) -> {
                            new BearerTokenAccessDeniedHandler().handle(request, response, exception);
                            ProblemJson.write(response, ErrorCode.ACCESS_DENIED);
                        }))
                // Created here, not as a bean, so it only runs inside this chain.
                .addFilterAfter(new RateLimitFilter(new RateLimiter(requestsPerMinute, clock)),
                        BearerTokenAuthenticationFilter.class)
                .build();
    }
}
