package com.creatorhub.auth.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
class JwtSigning {
    private final RSAPublicKey publicKey;
    private final RSAKey jwk;

    JwtSigning(AuthSettings settings, Environment environment) throws GeneralSecurityException, IOException {
        boolean localProfile = environment.acceptsProfiles(Profiles.of("dev", "test"));
        boolean production = environment.acceptsProfiles(Profiles.of("prod")) || !localProfile;
        if (production && (!settings.secureCookies() || !"https".equals(settings.frontendUrl().getScheme()))) {
            throw new IllegalStateException("Production requires HTTPS and secure authentication cookies.");
        }
        RSAPrivateKey privateKey;
        if (settings.privateKey() != null && settings.publicKey() != null) {
            try (var privateStream = settings.privateKey().getInputStream();
                 var publicStream = settings.publicKey().getInputStream()) {
                privateKey = RsaKeyConverters.pkcs8().convert(privateStream);
                publicKey = RsaKeyConverters.x509().convert(publicStream);
            } catch (IOException | IllegalArgumentException exception) {
                throw new IllegalStateException("Could not load JWT signing keys.");
            }
        } else if (!production && environment.acceptsProfiles(Profiles.of("test"))
                && settings.privateKey() == null && settings.publicKey() == null) {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var keyPair = generator.generateKeyPair();
            privateKey = (RSAPrivateKey) keyPair.getPrivate();
            publicKey = (RSAPublicKey) keyPair.getPublic();
        } else {
            throw new IllegalStateException("Configure both JWT signing key files.");
        }
        if (publicKey == null || privateKey == null || publicKey.getModulus().bitLength() < 2048
                || !publicKey.getModulus().equals(privateKey.getModulus())) {
            throw new IllegalStateException("JWT signing keys must be a matching RSA pair of at least 2048 bits.");
        }
        String kid = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(publicKey.getEncoded()));
        jwk = new RSAKey.Builder(publicKey).privateKey(privateKey).keyID(kid).build();
    }

    String keyId() { return jwk.getKeyID(); }

    @Bean
    JwtEncoder jwtEncoder() {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));
    }

    @Bean
    JwtDecoder jwtDecoder(AuthSettings settings) {
        var decoder = NimbusJwtDecoder.withPublicKey(publicKey).signatureAlgorithm(SignatureAlgorithm.RS256).build();
        OAuth2TokenValidator<Jwt> requiredClaims = jwt -> {
            try {
                UUID.fromString(jwt.getSubject());
                UUID.fromString(jwt.getClaimAsString("sid"));
                UUID.fromString(jwt.getId());
                Instant issued = jwt.getIssuedAt();
                Instant expiry = jwt.getExpiresAt();
                if (issued != null && expiry != null && expiry.isAfter(issued)
                        && !issued.isAfter(Instant.now().plusSeconds(5))
                        && jwt.getAudience().contains(settings.audience())
                        && keyId().equals(jwt.getHeaders().get("kid"))) {
                    return OAuth2TokenValidatorResult.success();
                }
            } catch (IllegalArgumentException | NullPointerException ignored) {
                // Missing and malformed security claims are rejected with the same response.
            }
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(Duration.ZERO),
                new JwtIssuerValidator(settings.issuer()), requiredClaims));
        return decoder;
    }
}
