package com.creatorhub.auth.security;

import com.creatorhub.auth.AuthSessions;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class AccessIdentity implements Converter<Jwt, AbstractAuthenticationToken> {
    private final UserAccounts accounts;
    private final AuthSessions sessions;
    private final RoleHierarchy hierarchy;

    AccessIdentity(UserAccounts accounts, AuthSessions sessions, RoleHierarchy hierarchy) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.hierarchy = hierarchy;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID userId = UUID.fromString(jwt.getSubject());
        UUID sessionId = UUID.fromString(jwt.getClaimAsString("sid"));
        var account = accounts.findById(userId).filter(user -> user.status() == UserStatus.ACTIVE)
                .orElseThrow(() -> new OAuth2AuthenticationException("invalid_token"));
        if (!sessions.active(userId, sessionId)) {
            throw new OAuth2AuthenticationException("invalid_token");
        }
        var direct = account.roles().stream().map(role -> new SimpleGrantedAuthority("ROLE_" + role.name())).toList();
        return new JwtAuthenticationToken(jwt, hierarchy.getReachableGrantedAuthorities(direct));
    }
}
