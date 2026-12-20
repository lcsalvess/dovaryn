-- ============================================================
-- Harden the system migration user identity
-- ============================================================

-- Block concurrent changes between validation and constraint creation.
LOCK TABLE dovaryn_core.users IN ACCESS EXCLUSIVE MODE;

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
    BEGIN
        SELECT COUNT(*) FILTER (
            WHERE LOWER(BTRIM(username)) = 'system_migration'
            ),
               COUNT(*) FILTER (
                   WHERE LOWER(BTRIM(username)) = 'system_migration'
                       AND user_type = 'SYSTEM'
                   ),
               COUNT(*) FILTER (
                   WHERE user_type = 'HUMAN'
                       AND password IS NULL
                   ),
               COUNT(*) FILTER (
                   WHERE user_type = 'SYSTEM'
                       AND LOWER(BTRIM(username)) <> 'system_migration'
                       AND password IS NOT NULL
                   ),
               COUNT(*) FILTER (
                   WHERE LOWER(BTRIM(email)) =
                         'system-migration@internal.invalid'
                       AND LOWER(BTRIM(username)) <> 'system_migration'
                   )
        INTO
            matching_username_rows,
            system_migration_system_rows,
            human_users_without_password,
            other_system_users_with_password,
            reserved_email_conflicts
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
        WHERE LOWER(BTRIM(username)) = 'system_migration'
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

-- Any username recognized as the reserved identity must be stored in its
-- exact canonical form and can only belong to the designated SYSTEM user.
-- Its role and email are immutable through row updates.
--
-- The inactive status is deliberately not repeated here: it is enforced by
-- ck_users_system_migration_inactive (V11), which the application maps to a
-- business error. PostgreSQL reports the first violated check constraint in
-- alphabetical order, so duplicating the rule would hide that mapping.

ALTER TABLE dovaryn_core.users
    ADD CONSTRAINT ck_users_system_migration_identity
        CHECK (
            LOWER(BTRIM(username)) <> 'system_migration'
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
-- Case and surrounding whitespace are ignored when identifying
-- attempts to reuse the reserved address.

ALTER TABLE dovaryn_core.users
    ADD CONSTRAINT ck_users_reserved_system_migration_email
        CHECK (
            LOWER(BTRIM(email)) <> 'system-migration@internal.invalid'
                OR (
                LOWER(BTRIM(username)) = 'system_migration'
                    AND user_type = 'SYSTEM'
                )
            );

-- ============================================================
-- Immutable technical identity
-- ============================================================

-- CHECK constraints only see the new row, so a single UPDATE that changes
-- the username together with other identity fields would bypass them.
--
-- This trigger identifies the technical user by its previous state (OLD).
-- It runs before the existing V33 identity-update trigger and before the
-- CHECK constraints, reporting the constraint names already mapped by
-- DatabaseConstraint.
--
-- The protected identity fields include the internal ID, username, email,
-- user type, employee ID, full name and role.
--
-- The active status remains protected by the V11 constraint, but this
-- trigger explicitly reports the same mapped constraint when an attempt
-- is made to change it.
--
-- DELETE is also rejected to preserve the technical identity even when
-- no other database record references it.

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
            AND LOWER(BTRIM(OLD.username)) = 'system_migration'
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
