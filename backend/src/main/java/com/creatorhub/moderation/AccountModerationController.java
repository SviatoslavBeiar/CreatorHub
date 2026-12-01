package com.creatorhub.moderation;

import java.util.UUID;

import com.creatorhub.admin.AdminApi.Page;
import com.creatorhub.admin.AdminApi.Suspension;
import com.creatorhub.admin.AdminApi.UserDetail;
import com.creatorhub.admin.AdminApi.UserSummary;
import com.creatorhub.admin.AdministrationCommands;
import com.creatorhub.admin.AdministrationQueries;
import com.creatorhub.user.UserStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/moderation/users")
class AccountModerationController {

    private final AdministrationQueries queries;
    private final AdministrationCommands commands;

    AccountModerationController(AdministrationQueries queries, AdministrationCommands commands) {
        this.queries = queries;
        this.commands = commands;
    }

    @GetMapping
    Page<UserSummary> users(@RequestParam(required = false) @Size(max = 100) String query,
                            @RequestParam(required = false) UserStatus status,
                            @RequestParam(defaultValue = "0") int page, @RequestParam(required = false) Integer size) {
        return queries.ordinaryUsers(query, status, page, size);
    }

    @GetMapping("/{userId}")
    UserDetail user(@PathVariable UUID userId) {
        return queries.ordinaryUser(userId);
    }

    @PostMapping("/{userId}/suspend")
    UserDetail suspend(@PathVariable UUID userId, @Valid @RequestBody Suspension request) {
        return commands.suspendOrdinaryUser(userId, request);
    }
}
