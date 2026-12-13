package com.creatorhub.user.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.entity.UserAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<UserAccount, UUID> {

    String ACTIVE_ACCOUNT = """
            (u.status = com.creatorhub.user.UserStatus.ACTIVE
                or (u.status = com.creatorhub.user.UserStatus.SUSPENDED and u.suspendedUntil <= :now))
            """;

    @Query("""
            select u.id as accountId, r.name as role
            from UserAccount u left join u.roleAssignments assignment left join assignment.role r
            where u.id = :id and
            """ + ACTIVE_ACCOUNT)
    List<ActiveRole> activeRoles(@Param("id") UUID id, @Param("now") Instant now);

    @Query("""
            select case when count(u) > 0 then true else false end
            from UserAccount u where u.id = :id and
            """ + ACTIVE_ACCOUNT)
    boolean isActive(@Param("id") UUID id, @Param("now") Instant now);

    interface ActiveRole {
        GlobalRole getRole();
    }

    @Query(value = """
            select * from users
            where lower(email) = lower(cast(:email as varchar) collate pg_catalog.pg_unicode_fast)
            """, nativeQuery = true)
    Optional<UserAccount> findByEmail(@Param("email") String email);

    @Query(value = """
            select * from users
            where lower(username) = lower(cast(:username as varchar) collate pg_catalog."C")
            """, nativeQuery = true)
    Optional<UserAccount> findByUsername(@Param("username") String username);

    @Query(value = """
            select count(*) from user_roles ur
            join roles r on r.id = ur.role_id
            join users u on u.id = ur.user_id
            where r.name = 'ADMIN' and
                (u.status = 'ACTIVE' or (u.status = 'SUSPENDED' and u.suspended_until <= :now))
            """, nativeQuery = true)
    long countUsableAdmins(@Param("now") Instant now);

    @Query(value = """
            select exists(select 1 from user_roles ur join roles r on r.id = ur.role_id where r.name = 'ADMIN')
            """, nativeQuery = true)
    boolean hasAnyAdmin();
}
