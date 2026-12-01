package com.creatorhub.user.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.user.entity.UserAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<UserAccount, UUID> {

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
