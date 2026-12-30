-- Preserve the original schema resolution for historical migrations.
-- V1-V34 rely on public as the first schema in the search path.
--
-- V35-V36 explicitly reference dovaryn_core while it is the
-- application schema.
--
-- V37 renames dovaryn_core to core. It handles this transition
-- using explicit schema qualification.
-- Migrations after V37 must explicitly qualify application objects
-- with core and audit objects with audit.
--
-- Flyway's history table is maintained separately in the flyway schema,
-- which is intentionally excluded from the search path.

SET search_path TO public, dovaryn_core, core;
