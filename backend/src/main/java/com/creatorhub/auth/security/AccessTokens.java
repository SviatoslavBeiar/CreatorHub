package com.creatorhub.auth.security;

import com.creatorhub.user.GlobalRole;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
public class AccessTokens {
    private final JwtEncoder encoder;
    private final String keyId;
    private final AuthSettings settings;

    AccessTokens(JwtEncoder encoder, JwtSigning signing, AuthSettings settings) {
        this.encoder = encoder;
        this.keyId = signing.keyId();
        this.settings = settings;
    }

    public String issue(UUID userId, UUID sessionId, Set<GlobalRole> roles, Instant now) {
        var claims = JwtClaimsSet.builder().issuer(settings.issuer()).audience(List.of(settings.audience()))
                .subject(userId.toString()).issuedAt(now).expiresAt(now.plus(settings.accessTtl()))
                .id(UUID.randomUUID().toString()).claim("sid", sessionId.toString())
                .claim("roles", roles.stream().map(GlobalRole::name).sorted().toList()).build();
        var header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
