package com.creatorhub.moderation;

import com.creatorhub.admin.AdminApi.Page;
import com.creatorhub.moderation.ModerationApi.Assignment;
import com.creatorhub.moderation.ModerationApi.CaseDetail;
import com.creatorhub.moderation.ModerationApi.CaseStatus;
import com.creatorhub.moderation.ModerationApi.CaseSummary;
import com.creatorhub.moderation.ModerationApi.Category;
import com.creatorhub.moderation.ModerationApi.Decision;
import com.creatorhub.moderation.ModerationApi.Reason;
import com.creatorhub.moderation.ModerationApi.ReportReceipt;
import com.creatorhub.moderation.ModerationApi.SubmitReport;
import com.creatorhub.moderation.ModerationApi.TargetType;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class ContentModerationController {
    private static final String CASES = "/moderation/cases";
    private final ModerationCases cases;

    ContentModerationController(ModerationCases cases) {
        this.cases = cases;
    }

    @PostMapping("/reports")
    ResponseEntity<ReportReceipt> submit(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SubmitReport report) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(cases.submit(jwt, report));
    }

    @GetMapping("/reports")
    ResponseEntity<Page<ReportReceipt>> history(@AuthenticationPrincipal Jwt jwt,
                                                @RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        return privateResponse(cases.history(jwt, page, size));
    }

    @GetMapping(CASES)
    ResponseEntity<Page<CaseSummary>> queue(@AuthenticationPrincipal Jwt jwt,
                                           @RequestParam(required = false) CaseStatus status,
                                           @RequestParam(required = false) TargetType targetType,
                                           @RequestParam(required = false) Category category,
                                           @RequestParam(required = false) Instant from,
                                           @RequestParam(required = false) Instant to,
                                           @RequestParam(required = false) String query,
                                           @RequestParam(defaultValue = "0") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        return privateResponse(cases.queue(jwt, status, targetType, category, from, to, query, page, size));
    }

    @GetMapping(CASES + "/{id}")
    ResponseEntity<CaseDetail> details(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                       @RequestParam(defaultValue = "0") int reportPage,
                                       @RequestParam(defaultValue = "20") int reportSize) {
        return privateResponse(cases.details(jwt, id, reportPage, reportSize));
    }

    @PostMapping(CASES + "/{id}/assign")
    ResponseEntity<CaseDetail> assign(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                      @RequestBody(required = false) Assignment request) {
        return privateResponse(cases.assign(jwt, id, request == null ? null : request.assigneeId()));
    }

    @PostMapping(CASES + "/{id}/resolve")
    ResponseEntity<CaseDetail> resolve(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                       @Valid @RequestBody Decision request) {
        return privateResponse(cases.resolve(jwt, id, request.reason(), request.action()));
    }

    @PostMapping(CASES + "/{id}/dismiss")
    ResponseEntity<CaseDetail> dismiss(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                       @Valid @RequestBody Reason request) {
        return privateResponse(cases.dismiss(jwt, id, request.reason()));
    }

    @PostMapping(CASES + "/{id}/restore")
    ResponseEntity<CaseDetail> restore(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                       @Valid @RequestBody Reason request) {
        return privateResponse(cases.restore(jwt, id, request.reason()));
    }

    private static <T> ResponseEntity<T> privateResponse(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
