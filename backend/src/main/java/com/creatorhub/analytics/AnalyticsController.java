package com.creatorhub.analytics;

import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/v1/creators/me/analytics")
class AnalyticsController {
    private final CreatorAnalytics analytics;

    AnalyticsController(CreatorAnalytics analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/overview")
    ResponseEntity<AnalyticsModels.Overview> overview(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Integer days, @RequestParam(required = false) String start,
            @RequestParam(required = false) String end, @RequestParam(required = false) String timezone,
            @RequestParam(required = false) String currency) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(analytics.overview(jwt, days, start, end, timezone, currency));
    }

    @GetMapping("/export")
    ResponseEntity<byte[]> export(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Integer days, @RequestParam(required = false) String start,
            @RequestParam(required = false) String end, @RequestParam(required = false) String timezone,
            @RequestParam(required = false) String currency, @RequestParam(defaultValue = "revenue") String report) {
        AnalyticsCsv.Report selected = AnalyticsCsv.Report.parse(report);
        var overview = analytics.overview(jwt, days, start, end, timezone, currency);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("creatorhub-" + report + ".csv").build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8)).body(AnalyticsCsv.export(selected, overview));
    }
}
