-- Preserve the original schema resolution for historical migrations.
-- V1-V34 rely on public as the first schema in the search path.
-- V35 moves application objects to dovaryn_core.
--
-- Flyway's history table is maintained separately in the flyway schema.
-- New migrations must explicitly qualify application objects with
-- dovaryn_core and must not rely on the migration metadata schema
-- being present in the search path.

SET search_path TO public, dovaryn_core;
