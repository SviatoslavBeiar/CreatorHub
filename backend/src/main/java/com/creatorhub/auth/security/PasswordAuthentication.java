package com.creatorhub.auth.security;

import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

@Configuration(proxyBeanMethods = false)
class PasswordAuthentication {
    private static final String ARGON_PREFIX = "{argon2}";
    private static final String BCRYPT_PREFIX = "{bcrypt}";
    private static final Pattern BCRYPT_HASH = Pattern.compile("\\$2[aby]\\$[0-9]{2}\\$[./A-Za-z0-9]{53}");

    @Bean
    PasswordEncoder passwordEncoder(AuthSettings settings) {
        var argon = new Argon2PasswordEncoder(16, 32, 1, settings.argonMemoryKib(), settings.argonIterations());
        var bcrypt = new BCryptPasswordEncoder();
        return new PasswordEncoder() {
            @Override
            public String encode(CharSequence raw) {
                return ARGON_PREFIX + argon.encode(raw);
            }

            @Override
            public boolean matches(CharSequence raw, String encoded) {
                if (encoded == null) return false;
                if (encoded.startsWith(ARGON_PREFIX)) {
                    return argon.matches(raw, encoded.substring(ARGON_PREFIX.length()));
                }
                String legacy = encoded.startsWith(BCRYPT_PREFIX) ? encoded.substring(BCRYPT_PREFIX.length()) : encoded;
                return BCRYPT_HASH.matcher(legacy).matches()
                        && raw.toString().getBytes(StandardCharsets.UTF_8).length <= 72 && bcrypt.matches(raw, legacy);
            }
        };
    }

    @Bean
    AuthenticationManager authenticationManager(UserAccounts users, PasswordEncoder encoder) {
        var provider = new DaoAuthenticationProvider(email -> users.findByEmail(email).map(Principal::new)
                .orElseThrow(() -> new UsernameNotFoundException("Invalid credentials.")));
        provider.setPasswordEncoder(encoder);
        provider.setPreAuthenticationChecks(ignored -> { });
        provider.setPostAuthenticationChecks(user -> {
            if (!user.isEnabled()) {
                throw new DisabledException("Invalid credentials.");
            }
        });
        var delegate = new ProviderManager(provider);
        return request -> {
            var result = delegate.authenticate(request);
            var user = (Principal) result.getPrincipal();
            return UsernamePasswordAuthenticationToken.authenticated(user.account(), null, result.getAuthorities());
        };
    }

    private record Principal(UserAccounts.Account account) implements UserDetails {
        @Override public String getUsername() { return account.email(); }
        @Override public String getPassword() { return account.passwordHash(); }
        @Override public boolean isEnabled() { return account.status() == UserStatus.ACTIVE; }
        @Override public java.util.Collection<? extends org.springframework.security.core.GrantedAuthority> getAuthorities() {
            return AuthorityUtils.NO_AUTHORITIES;
        }
    }
}
