package com.creatorhub.medialibrary;

import java.time.Duration;
import java.util.Map;

import com.creatorhub.medialibrary.LibraryAsset.Category;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("creatorhub.library")
record LibrarySettings(
        @DefaultValue("2147483648") @Min(1) @Max(1099511627776L) long quotaBytes,
        @DefaultValue("20971520") @Min(1) @Max(20971520) long maxImageBytes,
        @DefaultValue("262144000") @Min(1) @Max(262144000) long maxVideoBytes,
        @DefaultValue("52428800") @Min(1) @Max(52428800) long maxAudioBytes,
        @DefaultValue("52428800") @Min(1) @Max(52428800) long maxDocumentBytes,
        @DefaultValue("5m") Duration deliveryTtl,
        @DefaultValue("1h") Duration pendingRetention) {

    LibrarySettings {
        if (deliveryTtl.compareTo(Duration.ofSeconds(1)) < 0 || deliveryTtl.compareTo(Duration.ofMinutes(15)) > 0
                || pendingRetention.compareTo(Duration.ofMinutes(5)) < 0) {
            throw new IllegalArgumentException("Invalid media grant lifetime or pending-upload retention.");
        }
    }

    long limit(Category category) {
        return switch (category) {
            case IMAGE -> maxImageBytes;
            case VIDEO -> maxVideoBytes;
            case AUDIO -> maxAudioBytes;
            case DOCUMENT -> maxDocumentBytes;
        };
    }

    Map<Category, Long> limits() {
        return Map.of(Category.IMAGE, maxImageBytes, Category.VIDEO, maxVideoBytes, Category.AUDIO, maxAudioBytes,
                Category.DOCUMENT, maxDocumentBytes);
    }
}
