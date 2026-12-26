package in.loco;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.*;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class Access {
    @Bean
    SecurityFilterChain chain(HttpSecurity http, Optional<Identity> identity) throws Exception {
        http.sessionManagement(s -> s.disable())
            .securityContext(s -> s.securityContextRepository(new NullSecurityContextRepository()))
            .requestCache(s -> s.disable())
            .csrf(cs -> cs.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                    .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
            .exceptionHandling(e -> e.authenticationEntryPoint((req,res,ex)->res.sendError(401)))
            .logout(l -> l.disable())
            .authorizeHttpRequests(a -> a
                .requestMatchers("/api/v1/auth/**","/api/v1/stations","/api/v1/trips").permitAll()
                .requestMatchers("/api/v1/lab/**","/api/v1/assist").permitAll()
                .requestMatchers("/api/v1/admin/**").hasRole("OPERATOR")
                .requestMatchers("/api/**").hasRole("PASSENGER")
                .anyRequest().permitAll());
        http.addFilterBefore(new OncePerRequestFilter() {
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                    throws IOException, ServletException {
                if (req.getRequestURI().startsWith("/api/")) {
                    ((CsrfToken)req.getAttribute(CsrfToken.class.getName())).getToken();
                    if (req.getCookies()!=null) {
                        for (var cookie : req.getCookies()) {
                            if (!cookie.getName().equals("LOCO")) continue;
                            identity.ifPresent(service -> service.owner(cookie.getValue()).ifPresent(id -> {
                                var grants=service.roles(id).stream()
                                    .map(r->new SimpleGrantedAuthority("ROLE_"+r)).toList();
                                SecurityContextHolder.getContext().setAuthentication(
                                    new UsernamePasswordAuthenticationToken(id.toString(),null,grants));
                            }));
                        }
                    }
                }
                chain.doFilter(req,res);
            }
        }, AnonymousAuthenticationFilter.class);
        return http.build();
    }
}
