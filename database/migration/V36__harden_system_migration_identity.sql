-- ============================================================
-- Harden the system migration user identity
-- ============================================================

-- Block concurrent changes between validation and constraint creation.
LOCK TABLE dovaryn_core.users IN ACCESS EXCLUSIVE MODE;

-- ============================================================
-- Java-compatible string normalization
-- ============================================================

-- Java String.trim() removes leading and trailing characters
-- whose code points are less than or equal to U+0020.
--
-- PostgreSQL BTRIM removes only the characters supplied in its
-- second argument. Build the complete U+0001..U+0020 character
-- set to reproduce Java String.trim() behavior.
--
-- U+0000 is intentionally excluded because PostgreSQL TEXT
-- cannot contain the null character.

CREATE FUNCTION dovaryn_core.trim_java(input_text TEXT)
    RETURNS TEXT
    LANGUAGE SQL
    IMMUTABLE
    STRICT
    SET search_path = pg_catalog, pg_temp
AS
$$
SELECT pg_catalog.btrim(
               $1,
               (SELECT pg_catalog.string_agg(
                               pg_catalog.chr(code_point),
                               '' ORDER BY code_point
                       )
                FROM pg_catalog.generate_series(1, 32)
                         AS code_points(code_point))
       );
$$;

COMMENT ON FUNCTION dovaryn_core.trim_java(TEXT) IS
    'Trims leading and trailing characters U+0001 through U+0020, matching Java String.trim().';

-- Do not expose the helper to PUBLIC by default.
-- The runtime role receives explicit EXECUTE through the privilege callback.

REVOKE ALL PRIVILEGES
    ON FUNCTION dovaryn_core.trim_java(TEXT)
    FROM PUBLIC;

-- ============================================================
-- Validate existing data before applying the new constraints
-- ============================================================

DO
$$
    DECLARE
        matching_username_rows           BIGINT;
        system_migration_system_rows     BIGINT;
        human_users_without_password     BIGINT;
        other_system_users_with_password BIGINT;
        reserved_email_conflicts         BIGINT;
        reserved_system_username_rows    BIGINT;
    BEGIN
        SELECT COUNT(*) FILTER (
            WHERE LOWER(dovaryn_core.trim_java(username))
                = 'system_migration'
            ),
               COUNT(*) FILTER (
                   WHERE LOWER(dovaryn_core.trim_java(username))
                             = 'system_migration'
                       AND user_type = 'SYSTEM'
                   ),
               COUNT(*) FILTER (
                   WHERE user_type = 'HUMAN'
                       AND password IS NULL
                   ),
               COUNT(*) FILTER (
                   WHERE user_type = 'SYSTEM'
                       AND LOWER(dovaryn_core.trim_java(username))
                             <> 'system_migration'
                       AND password IS NOT NULL
                   ),
               COUNT(*) FILTER (
                   WHERE LOWER(dovaryn_core.trim_java(email))
                             = 'system-migration@internal.invalid'
                       AND LOWER(dovaryn_core.trim_java(username))
                             <> 'system_migration'
                   ),
               COUNT(*) FILTER (
                   WHERE LOWER(dovaryn_core.trim_java(username))
                       = 'system'
                   )
        INTO
            matching_username_rows,
            system_migration_system_rows,
            human_users_without_password,
            other_system_users_with_password,
            reserved_email_conflicts,
            reserved_system_username_rows
        FROM dovaryn_core.users;

        IF matching_username_rows <> 1
            OR system_migration_system_rows <> 1 THEN
            RAISE EXCEPTION
                'Expected exactly one SYSTEM user named system_migration. Found % matching usernames and % SYSTEM users.',
                matching_username_rows,
                system_migration_system_rows;
        END IF;

        IF human_users_without_password > 0 THEN
            RAISE EXCEPTION
                'Cannot apply password policy: found % HUMAN users without passwords.',
                human_users_without_password;
        END IF;

        IF other_system_users_with_password > 0 THEN
            RAISE EXCEPTION
                'Cannot apply password policy: found % other SYSTEM users with passwords.',
                other_system_users_with_password;
        END IF;

        IF reserved_email_conflicts > 0 THEN
            RAISE EXCEPTION
                'Reserved email system-migration@internal.invalid is already used by another user.';
        END IF;

        IF reserved_system_username_rows > 0 THEN
            RAISE EXCEPTION
                'Cannot enforce reserved username system: found % conflicting users.',
                reserved_system_username_rows;
        END IF;
    END;
$$;

-- ============================================================
-- Allow passwords to be absent for SYSTEM users
-- ============================================================

ALTER TABLE dovaryn_core.users
    ALTER COLUMN password DROP NOT NULL;

-- ============================================================
-- Normalize the technical migration user
-- ============================================================

-- This runs before the protective trigger below.

DO
$$
    DECLARE
        updated_rows BIGINT;
    BEGIN
        UPDATE dovaryn_core.users
        SET username   = 'system_migration',
            email      = 'system-migration@internal.invalid',
            password   = NULL,
            role       = 'EMPLOYEE',
            active     = FALSE,
            updated_at = CURRENT_TIMESTAMP
        WHERE LOWER(dovaryn_core.trim_java(username))
            = 'system_migration'
          AND user_type = 'SYSTEM';

        GET DIAGNOSTICS updated_rows = ROW_COUNT;

        IF updated_rows <> 1 THEN
            RAISE EXCEPTION
                'Expected to update exactly one system_migration user, but updated % rows.',
                updated_rows;
        END IF;
    END;
$$;

-- ============================================================
-- Refresh legacy username constraints
-- ============================================================

-- V11: preserve the original constraint name because the
-- application maps this name to a specific business error.

ALTER TABLE dovaryn_core.users
    DROP CONSTRAINT ck_users_system_migration_inactive;

ALTER TABLE dovaryn_core.users
    ADD CONSTRAINT ck_users_system_migration_inactive
        CHECK (
            LOWER(dovaryn_core.trim_java(username))
                <> 'system_migration'
                OR active = FALSE
            );

-- V15: preserve the original constraint name and its existing
-- behavior while applying Java-compatible whitespace normalization.

ALTER TABLE dovaryn_core.users
    DROP CONSTRAINT ck_users_username_not_system;

ALTER TABLE dovaryn_core.users
    ADD CONSTRAINT ck_users_username_not_system
        CHECK (
            LOWER(dovaryn_core.trim_java(username)) <> 'system'
            );

-- ============================================================
-- Password policy by user type
-- ============================================================

ALTER TABLE dovaryn_core.users
    ADD CONSTRAINT ck_users_password_by_type
        CHECK (
            (user_type = 'HUMAN' AND password IS NOT NULL)
                OR
            (user_type = 'SYSTEM' AND password IS NULL)
            );

-- ============================================================
-- Technical migration identity
-- ============================================================

-- Any username recognized as the reserved identity must be stored
-- in its exact canonical form and can only belong to the designated
-- SYSTEM user.
--
-- Its role and email are immutable through row updates.
--
-- The inactive status is deliberately not repeated here: it is
-- enforced by ck_users_system_migration_inactive (V11).
--
-- PostgreSQL reports check violations according to constraint
-- evaluation order. Duplicating the inactive rule here would hide
-- the existing V11 business-error mapping.

ALTER TABLE dovaryn_core.users
    ADD CONSTRAINT ck_users_system_migration_identity
        CHECK (
            LOWER(dovaryn_core.trim_java(username))
                <> 'system_migration'
                OR (
                username = 'system_migration'
                    AND user_type = 'SYSTEM'
                    AND role = 'EMPLOYEE'
                    AND email = 'system-migration@internal.invalid'
                )
            );

-- ============================================================
-- Reserved technical email
-- ============================================================

-- The reserved email cannot be assigned to another user.
-- Case and Java-compatible surrounding whitespace are ignored
-- when identifying attempts to reuse the reserved address.

ALTER TABLE dovaryn_core.users
    ADD CONSTRAINT ck_users_reserved_system_migration_email
        CHECK (
            LOWER(dovaryn_core.trim_java(email))
                <> 'system-migration@internal.invalid'
                OR (
                LOWER(dovaryn_core.trim_java(username))
                    = 'system_migration'
                    AND user_type = 'SYSTEM'
                )
            );

-- ============================================================
-- Immutable technical identity
-- ============================================================

-- CHECK constraints only see the new row, so a single UPDATE that
-- changes the username together with other identity fields could
-- otherwise bypass the identity constraints.
--
-- This trigger identifies the technical user by its previous state
-- (OLD), preventing combined updates from replacing its identity.
--
-- The protected identity fields include the internal ID, username,
-- email, user type, employee ID, full name and role.
--
-- The active status remains protected by the V11 constraint, but
-- this trigger explicitly reports the same constraint name when
-- an attempt is made to change it.
--
-- DELETE is also rejected to preserve the technical identity even
-- when no other database record references it.

CREATE FUNCTION dovaryn_core.protect_system_migration_identity()
    RETURNS TRIGGER
    LANGUAGE plpgsql
    SET search_path = pg_catalog, pg_temp
AS
$$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION
            'The system_migration user cannot be deleted (ck_users_system_migration_identity).'
            USING ERRCODE = 'check_violation',
                CONSTRAINT = 'ck_users_system_migration_identity',
                SCHEMA = 'dovaryn_core',
                TABLE = 'users';
    END IF;

    IF NEW.id IS DISTINCT FROM OLD.id
        OR NEW.username IS DISTINCT FROM OLD.username
        OR NEW.email IS DISTINCT FROM OLD.email
        OR NEW.user_type IS DISTINCT FROM OLD.user_type
        OR NEW.employee_id IS DISTINCT FROM OLD.employee_id
        OR NEW.full_name IS DISTINCT FROM OLD.full_name
        OR NEW.role IS DISTINCT FROM OLD.role THEN
        RAISE EXCEPTION
            'The system_migration identity fields are immutable (ck_users_system_migration_identity).'
            USING ERRCODE = 'check_violation',
                CONSTRAINT = 'ck_users_system_migration_identity',
                SCHEMA = 'dovaryn_core',
                TABLE = 'users';
    END IF;

    IF NEW.active IS DISTINCT FROM OLD.active THEN
        RAISE EXCEPTION
            'The system_migration user must remain inactive (ck_users_system_migration_inactive).'
            USING ERRCODE = 'check_violation',
                CONSTRAINT = 'ck_users_system_migration_inactive',
                SCHEMA = 'dovaryn_core',
                TABLE = 'users';
    END IF;

    RETURN NEW;
END;
$$;

-- PostgreSQL executes triggers of the same kind alphabetically.
-- The guard must run before trg_users_prevent_identity_update from V33,
-- so attempts to change user_type or employee_id receive the mapped
-- system migration identity constraint as well.

CREATE TRIGGER trg_users_guard_system_migration_identity
    BEFORE UPDATE OR DELETE
    ON dovaryn_core.users
    FOR EACH ROW
    WHEN (
        OLD.user_type = 'SYSTEM'
            AND LOWER(dovaryn_core.trim_java(OLD.username))
            = 'system_migration'
        )
EXECUTE FUNCTION dovaryn_core.protect_system_migration_identity();

-- ============================================================
-- Constraint and trigger documentation
-- ============================================================

COMMENT ON CONSTRAINT ck_users_password_by_type
    ON dovaryn_core.users IS
    'HUMAN users must have a password; SYSTEM users must not have one.';

COMMENT ON CONSTRAINT ck_users_system_migration_identity
    ON dovaryn_core.users IS
    'The system_migration username must be exactly canonical and retain its reserved SYSTEM identity, EMPLOYEE role, and canonical internal email.';

COMMENT ON CONSTRAINT ck_users_reserved_system_migration_email
    ON dovaryn_core.users IS
    'The reserved system migration email can only belong to the designated SYSTEM user.';

COMMENT ON FUNCTION dovaryn_core.protect_system_migration_identity() IS
    'Rejects changes to the internal ID, username, email, user type, employee ID, full name, role or active status of system_migration, and prevents its deletion.';

COMMENT ON TRIGGER trg_users_guard_system_migration_identity
    ON dovaryn_core.users IS
    'Protects the technical identity against updates and deletion, including attempts to bypass row-level check constraints.';
