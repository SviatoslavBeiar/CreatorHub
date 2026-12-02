package com.creatorhub.user;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.ProfileResponses.PrivateProfile;
import com.creatorhub.user.ProfileResponses.PublicProfile;
import com.creatorhub.user.ProfileResponses.SearchPage;
import com.creatorhub.user.ProfileResponses.SocialLink;
import com.creatorhub.user.entity.UserAccount;
import com.creatorhub.user.entity.UserProfile;
import com.creatorhub.user.repository.UserProfileRepository;
import com.creatorhub.user.repository.UserRepository;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class UserProfiles {
    private final UserAccounts accounts;
    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final ProfileDirectory directory;
    private final Clock clock;

    UserProfiles(UserAccounts accounts, UserRepository users, UserProfileRepository profiles,
                 ProfileDirectory directory, Clock clock) {
        this.accounts = accounts;
        this.users = users;
        this.profiles = profiles;
        this.directory = directory;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PrivateProfile current(UUID owner) {
        UserAccount user = users.findById(owner).filter(account -> account.effectiveStatus(clock.instant()) == UserStatus.ACTIVE)
                .orElseThrow(UserProfiles::inactiveSession);
        return privateProfile(user, profile(owner), directory.links(owner));
    }

    @Transactional
    public PrivateProfile update(UUID owner, ProfilePatch patch) {
        accounts.lock(owner).filter(account -> account.status() == UserStatus.ACTIVE)
                .orElseThrow(UserProfiles::inactiveSession);
        UserAccount user = users.findById(owner).orElseThrow(UserProfiles::inactiveSession);
        UserProfile profile = profile(owner);
        List<SocialLink> links = directory.links(owner);

        boolean renamed = rename(user, patch.username());
        String display = Objects.requireNonNullElse(patch.displayName(), profile.getDisplayName());
        String bio = patch.bio().apply(profile.getBio());
        String location = patch.location().apply(profile.getLocation());
        ProfileVisibility visibility = Objects.requireNonNullElse(patch.visibility(), profile.getVisibility());
        List<SocialLink> nextLinks = Objects.requireNonNullElse(patch.socialLinks(), links);
        boolean linksChanged = !nextLinks.equals(links);

        if (renamed || linksChanged || !display.equals(profile.getDisplayName()) || !Objects.equals(bio, profile.getBio())
                || !Objects.equals(location, profile.getLocation()) || visibility != profile.getVisibility()) {
            profile.update(display, bio, location, visibility, clock.instant());
            try {
                users.flush();
            } catch (DataIntegrityViolationException exception) {
                if (exception.getCause() instanceof ConstraintViolationException violation
                        && "ux_users_username_lower".equals(violation.getConstraintName())) {
                    throw unavailableUsername();
                }
                throw exception;
            }
            if (linksChanged) {
                directory.replaceLinks(owner, nextLinks);
            }
        }
        return privateProfile(user, profile, nextLinks);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublicProfile publicProfile(String username, boolean registered) {
        if (!username.matches("[A-Za-z0-9_]{3,32}")) {
            throw profileNotFound();
        }
        return directory.find(username, registered, clock.instant()).orElseThrow(UserProfiles::profileNotFound);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SearchPage search(String query, int page, int size, boolean registered) {
        String term = query.strip();
        int length = term.codePointCount(0, term.length());
        if (length < 2 || length > 100 || term.codePoints().anyMatch(Character::isISOControl)) {
            throw ProfilePatch.invalid("Search must contain between 2 and 100 characters.");
        }
        if (page < 0 || size < 1 || size > 50) {
            throw ProfilePatch.invalid("Use a nonnegative page and a page size between 1 and 50.");
        }
        return directory.search(term, page, size, registered, clock.instant());
    }

    private UserProfile profile(UUID owner) {
        return profiles.findByUserId(owner).orElseThrow(UserProfiles::profileNotFound);
    }

    private static boolean rename(UserAccount user, String input) {
        if (input == null || input.equals(user.getUsername())) {
            return false;
        }
        String username = UsernamePolicy.normalize(input);
        if (!UsernamePolicy.isAssignable(username)) {
            throw ProfilePatch.invalid("Use 3 to 32 ASCII letters, numbers or underscores and choose a non-reserved username.");
        }
        if (username.equals(user.getUsername())) {
            return false;
        }
        user.rename(username);
        return true;
    }

    static ApiProblem profileNotFound() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "profile_not_found", "This profile is unavailable.");
    }

    private static ApiProblem inactiveSession() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "A valid session is required.");
    }

    private static ApiProblem unavailableUsername() {
        return new ApiProblem(HttpStatus.CONFLICT, "username_unavailable", "This username is unavailable.");
    }

    private static PrivateProfile privateProfile(UserAccount user, UserProfile profile, List<SocialLink> links) {
        return new PrivateProfile(user.getId(), user.getEmail(), user.getUsername(), profile.getDisplayName(),
                profile.getBio(), profile.getLocation(), profile.getVisibility(), ProfileAccess.mediaUrl(profile.getAvatarId()),
                ProfileAccess.mediaUrl(profile.getCoverId()), links, user.getCreatedAt(), profile.getUpdatedAt());
    }
}
