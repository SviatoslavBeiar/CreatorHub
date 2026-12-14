package com.creatorhub.admin;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import com.creatorhub.admin.AdminApi.AuditAction;
import com.creatorhub.admin.AdminApi.AuditEvent;
import com.creatorhub.admin.AdminApi.FinancialOverview;
import com.creatorhub.admin.AdminApi.Overview;
import com.creatorhub.admin.AdminApi.Page;
import com.creatorhub.admin.AdminApi.Reason;
import com.creatorhub.admin.AdminApi.RoleReplacement;
import com.creatorhub.admin.AdminApi.Roles;
import com.creatorhub.admin.AdminApi.Suspension;
import com.creatorhub.admin.AdminApi.UserDetail;
import com.creatorhub.admin.AdminApi.UserSummary;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
class AdminController {

    private final AdministrationQueries queries;
    private final AdministrationCommands commands;
    private final AdminFinancialReports financialReports;

    AdminController(AdministrationQueries queries, AdministrationCommands commands, AdminFinancialReports financialReports) {
        this.queries = queries;
        this.commands = commands;
        this.financialReports = financialReports;
    }

    @GetMapping("/overview")
    Overview overview() {
        return queries.overview();
    }

    @GetMapping("/financial-overview")
    ResponseEntity<FinancialOverview> financialOverview(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(financialReports.overview(from, to));
    }

    @GetMapping("/users")
    Page<UserSummary> users(@RequestParam(required = false) @Size(max = 100) String query,
                            @RequestParam(required = false) GlobalRole role,
                            @RequestParam(required = false) UserStatus status,
                            @RequestParam(defaultValue = "0") int page, @RequestParam(required = false) Integer size) {
        return queries.users(query, role, status, page, size);
    }

    @GetMapping("/users/{userId}")
    UserDetail user(@PathVariable UUID userId) {
        return queries.user(userId);
    }

    @GetMapping("/users/{userId}/roles")
    Roles roles(@PathVariable UUID userId) {
        return queries.roles(userId);
    }

    @PutMapping("/users/{userId}/roles")
    UserDetail replaceRoles(@PathVariable UUID userId, @Valid @RequestBody RoleReplacement request) {
        return commands.replaceRoles(userId, request);
    }

    @PostMapping("/users/{userId}/suspend")
    UserDetail suspend(@PathVariable UUID userId, @Valid @RequestBody Suspension request) {
        return commands.suspend(userId, request);
    }

    @PostMapping("/users/{userId}/ban")
    UserDetail ban(@PathVariable UUID userId, @Valid @RequestBody Reason request) {
        return commands.ban(userId, request.reason());
    }

    @PostMapping("/users/{userId}/restore")
    UserDetail restore(@PathVariable UUID userId, @Valid @RequestBody Reason request) {
        return commands.restore(userId, request.reason());
    }

    @GetMapping("/audit-logs")
    Page<AuditEvent> audit(@RequestParam(required = false) AuditAction action,
                          @RequestParam(required = false) UUID actorId, @RequestParam(required = false) UUID targetId,
                          @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
                          @RequestParam(defaultValue = "0") int page, @RequestParam(required = false) Integer size) {
        return queries.audit(action, actorId, targetId, from, to, page, size);
    }
}
