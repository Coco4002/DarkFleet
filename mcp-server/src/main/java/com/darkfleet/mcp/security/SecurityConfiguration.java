package com.darkfleet.mcp.security;

import com.darkfleet.mcp.McpProperties;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;

/**
 * Only the health probe is open; {@code /mcp} and everything else need the bearer token. There are no
 * cookies or sessions, so a browser can't be tricked into calling the server with someone's rights
 * (no CSRF exposure). This module doesn't use the shared {@code darkfleet-security}: the internal
 * service key it holds for Vessel Intelligence must not open {@code /mcp}.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    /** No password accounts; this also stops Spring Boot from generating a default user. */
    @Bean
    UserDetailsService noUsers() {
        return new InMemoryUserDetailsManager();
    }

    @Bean
    SecurityFilterChain mcpSecurity(HttpSecurity http, McpProperties properties) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, ex) -> {
                    response.setHeader("WWW-Authenticate", "Bearer");
                    response.sendError(HttpStatus.UNAUTHORIZED.value());
                }))
                .addFilterBefore(new BearerTokenFilter(properties.token()), BasicAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        // the original request was authorized; its async (streaming) and error dispatches carry no token
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .anyRequest().authenticated());
        return http.build();
    }
}
