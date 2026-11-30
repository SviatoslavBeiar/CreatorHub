package com.creatorhub.user.entity;

import java.util.UUID;

import com.creatorhub.user.GlobalRole;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "roles")
public class Role {

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32, updatable = false)
    private GlobalRole name;

    protected Role() {}

    public GlobalRole getName() {
        return name;
    }
}
