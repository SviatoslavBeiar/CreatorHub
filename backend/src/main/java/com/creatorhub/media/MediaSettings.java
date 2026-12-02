package com.creatorhub.media;

import java.net.URI;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("creatorhub.media")
record MediaSettings(
        @DefaultValue("http://127.0.0.1:9000") URI endpoint,
        @DefaultValue("creatorhub-profile-media") String bucket,
        @DefaultValue("us-east-1") String region,
        String accessKey,
        String secretKey,
        @DefaultValue("5242880") @Min(1) @Max(10485760) int maxAvatarBytes,
        @DefaultValue("10485760") @Min(1) @Max(10485760) int maxCoverBytes,
        @DefaultValue("7000") @Min(1) @Max(12000) int maxDimension,
        @DefaultValue("24000000") @Min(1) @Max(36000000) long maxPixels) {

    @Override
    public String toString() {
        return "MediaSettings[bucket=" + bucket + "]";
    }
}
