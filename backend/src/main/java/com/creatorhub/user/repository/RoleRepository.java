package com.creatorhub.user.repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.entity.Role;
import org.springframework.data.repository.Repository;

public interface RoleRepository extends Repository<Role, UUID> {

    Optional<Role> findByName(GlobalRole name);

    List<Role> findByNameIn(Set<GlobalRole> names);
}
