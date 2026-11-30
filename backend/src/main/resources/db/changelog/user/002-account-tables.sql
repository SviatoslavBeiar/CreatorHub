--liquibase formatted sql

--changeset creatorhub:002-user-tables
CREATE TABLE users (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    email varchar(254) COLLATE pg_unicode_fast NOT NULL,
    username varchar(32) COLLATE "C" NOT NULL,
    password_hash varchar(255) NOT NULL,
    status varchar(32) NOT NULL DEFAULT 'PENDING_VERIFICATION',
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_users PRIMARY KEY (id),
    CONSTRAINT ck_users_email CHECK (email ~ '^[^@[:space:]]+@[^@[:space:]]+$'),
    CONSTRAINT ck_users_username CHECK (username ~ '^[A-Za-z0-9_]{3,32}$'),
    CONSTRAINT ck_users_password_hash CHECK (
        password_hash COLLATE "C" ~ '^([{][A-Za-z0-9][A-Za-z0-9@._-]*[}]|[$][A-Za-z0-9][A-Za-z0-9-]*[$])[!-~]{16,}$'
        AND password_hash COLLATE "C" !~* '^[{]noop[}]'
    ),
    CONSTRAINT ck_users_status CHECK (status IN ('PENDING_VERIFICATION', 'ACTIVE', 'SUSPENDED', 'BANNED', 'DEACTIVATED')),
    CONSTRAINT ck_users_audit_dates CHECK (updated_at >= created_at)
);

CREATE UNIQUE INDEX ux_users_email_lower ON users (lower(email));
CREATE UNIQUE INDEX ux_users_username_lower ON users (lower(username));

CREATE TABLE roles (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    name varchar(32) NOT NULL,
    CONSTRAINT pk_roles PRIMARY KEY (id),
    CONSTRAINT uq_roles_name UNIQUE (name),
    CONSTRAINT ck_roles_name CHECK (name IN ('USER', 'CREATOR', 'MODERATOR', 'ADMIN'))
);

CREATE TABLE user_roles (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL,
    role_id uuid NOT NULL,
    assigned_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_user_roles PRIMARY KEY (id),
    CONSTRAINT uq_user_roles_user_role UNIQUE (user_id, role_id),
    CONSTRAINT fk_user_roles_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_user_roles_role FOREIGN KEY (role_id) REFERENCES roles (id) ON DELETE RESTRICT
);

CREATE INDEX ix_user_roles_role_id ON user_roles (role_id);

CREATE TABLE user_profiles (
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL,
    display_name varchar(100) NOT NULL,
    bio varchar(1000),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_user_profiles PRIMARY KEY (id),
    CONSTRAINT uq_user_profiles_user_id UNIQUE (user_id),
    CONSTRAINT fk_user_profiles_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT ck_user_profiles_display_name CHECK (display_name <> '' AND display_name !~ '^[[:space:]]|[[:space:]]$'),
    CONSTRAINT ck_user_profiles_audit_dates CHECK (updated_at >= created_at)
);

--rollback DROP TABLE user_profiles;
--rollback DROP TABLE user_roles;
--rollback DROP TABLE roles;
--rollback DROP TABLE users;

--changeset creatorhub:002-global-roles
INSERT INTO roles (id, name) VALUES
    ('00000000-0000-4000-8000-000000000001', 'USER'),
    ('00000000-0000-4000-8000-000000000002', 'CREATOR'),
    ('00000000-0000-4000-8000-000000000003', 'MODERATOR'),
    ('00000000-0000-4000-8000-000000000004', 'ADMIN');

--rollback DELETE FROM roles WHERE id IN ('00000000-0000-4000-8000-000000000001', '00000000-0000-4000-8000-000000000002', '00000000-0000-4000-8000-000000000003', '00000000-0000-4000-8000-000000000004');
