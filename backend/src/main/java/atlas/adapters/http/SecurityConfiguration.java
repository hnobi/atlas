package atlas.adapters.http;

import atlas.adapters.http.ServerSettings.SignIn;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sign-in through the identity provider, then a session cookie. Tokens stay on the server. Being signed in
 * gives no access to any book: BookService checks grants on every call.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {
  /** Contacts the provider, so a wrong issuer stops the server from starting. */
  @Bean
  ClientRegistrationRepository clientRegistrations(ServerSettings settings) {
    SignIn signIn = settings.signIn();
    ClientRegistration registration = ClientRegistrations.fromIssuerLocation(signIn.issuer())
        .registrationId("atlas")
        .clientId(signIn.clientId())
        .clientSecret(signIn.clientSecret())
        .scope("openid")
        .build();
    return new InMemoryClientRegistrationRepository(registration);
  }

  @Bean
  SecurityFilterChain security(HttpSecurity http, JsonMapper json) throws Exception {
    return http
        // The app itself holds no data, so anyone may load it. Everything it shows comes from /v1.
        .authorizeHttpRequests(a -> a
            .requestMatchers(HttpMethod.GET, "/", "/index.html", "/assets/**", "/books", "/books/**",
                "/health/live", "/health/ready").permitAll()
            .anyRequest().authenticated())
        .headers(h -> h
            .contentSecurityPolicy(p -> p.policyDirectives("default-src 'self'; object-src 'none'; "
                + "base-uri 'none'; form-action 'self'; frame-ancestors 'none'"))
            // Sent only over HTTPS. Other names below the same domain are not ours to decide about.
            .httpStrictTransportSecurity(s -> s.maxAgeInSeconds(31_536_000).includeSubDomains(false))
            .referrerPolicy(r -> r.policy(ReferrerPolicy.SAME_ORIGIN)))
        .oauth2Login(o -> o.defaultSuccessUrl("/", true))
        .csrf(CsrfConfigurer::spa)
        .logout(l -> l.logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
        .exceptionHandling(e -> e
            .authenticationEntryPoint((request, response, cause) -> ApiErrors.write(
                response, json, HttpStatus.UNAUTHORIZED, "SIGN_IN_REQUIRED", "Sign in at /oauth2/authorization/atlas"))
            .accessDeniedHandler((request, response, cause) -> ApiErrors.write(
                response, json, HttpStatus.FORBIDDEN, "CSRF_TOKEN_REQUIRED",
                "Send the XSRF-TOKEN cookie's value in the X-XSRF-TOKEN header")))
        .build();
  }
}
