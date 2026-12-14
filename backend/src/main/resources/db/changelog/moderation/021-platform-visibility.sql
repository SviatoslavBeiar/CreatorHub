--liquibase formatted sql

--changeset creatorhub:021-platform-visibility
alter table creator_profiles add column platform_hidden_at timestamptz;
alter table posts add column platform_hidden_at timestamptz;
alter table comments add column platform_hidden_at timestamptz;

--rollback alter table comments drop column platform_hidden_at;
--rollback alter table posts drop column platform_hidden_at;
--rollback alter table creator_profiles drop column platform_hidden_at;
