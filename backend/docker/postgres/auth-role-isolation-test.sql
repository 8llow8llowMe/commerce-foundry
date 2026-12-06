-- verify-auth-role-isolation.sh의 일회성 DB에서만 실행하는 합성 픽스처.
CREATE ROLE commerce_ddl NOLOGIN;
CREATE ROLE auth_app LOGIN;
CREATE SCHEMA auth AUTHORIZATION commerce_ddl;
CREATE SCHEMA product AUTHORIZATION commerce_ddl;

SET ROLE commerce_ddl;
CREATE TABLE auth.existing_probe (id integer PRIMARY KEY, payload text NOT NULL);
CREATE TABLE product.isolation_probe (id integer PRIMARY KEY, payload text NOT NULL);
INSERT INTO product.isolation_probe VALUES (1, 'synthetic product');
RESET ROLE;

REVOKE CONNECT ON DATABASE commerce_foundry FROM PUBLIC;
GRANT CONNECT ON DATABASE commerce_foundry TO auth_app;
GRANT USAGE, CREATE ON SCHEMA auth TO auth_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA auth TO auth_app;
ALTER DEFAULT PRIVILEGES FOR ROLE commerce_ddl IN SCHEMA auth
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO auth_app;

SET ROLE commerce_ddl;
CREATE TABLE auth.future_probe (id integer PRIMARY KEY, payload text NOT NULL);
RESET ROLE;

DO $$
BEGIN
    IF has_schema_privilege('auth_app', 'product', 'USAGE, CREATE') THEN
        RAISE EXCEPTION 'unexpected auth_app privilege on product schema';
    END IF;
    IF has_table_privilege(
        'auth_app', 'product.isolation_probe',
        'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER, MAINTAIN'
    ) THEN
        RAISE EXCEPTION 'unexpected auth_app privilege on product table';
    END IF;
    RAISE NOTICE 'PASS no auth_app privileges on the product schema or fixture table';
END
$$;

\connect commerce_foundry auth_app

DO $$
DECLARE
    probe_table regclass;
    actual text;
    remaining bigint;
BEGIN
    IF session_user <> 'auth_app' OR current_user <> 'auth_app' THEN
        RAISE EXCEPTION 'expected a session authenticated as auth_app';
    END IF;

    FOREACH probe_table IN ARRAY ARRAY['auth.existing_probe'::regclass, 'auth.future_probe'::regclass]
    LOOP
        EXECUTE format('INSERT INTO %s VALUES (1, $1)', probe_table) USING 'inserted';
        EXECUTE format('UPDATE %s SET payload = $1 WHERE id = 1', probe_table) USING 'updated';
        EXECUTE format('SELECT payload FROM %s WHERE id = 1', probe_table) INTO actual;
        IF actual IS DISTINCT FROM 'updated' THEN
            RAISE EXCEPTION 'unexpected DML result on %', probe_table;
        END IF;

        EXECUTE format('DELETE FROM %s WHERE id = 1', probe_table);
        EXECUTE format('SELECT count(*) FROM %s', probe_table) INTO remaining;
        IF remaining <> 0 THEN
            RAISE EXCEPTION 'DELETE did not remove the row on %', probe_table;
        END IF;
        RAISE NOTICE 'PASS auth_app DML on %', probe_table;
    END LOOP;
END
$$;

CREATE TABLE auth.app_owned_probe (id integer PRIMARY KEY);
ALTER TABLE auth.app_owned_probe ADD COLUMN payload text;
DROP TABLE auth.app_owned_probe;
\echo PASS auth_app DDL on its own table in auth

DO $$
DECLARE
    statement text;
BEGIN
    FOREACH statement IN ARRAY ARRAY[
        'SELECT payload FROM product.isolation_probe WHERE id = 1',
        'INSERT INTO product.isolation_probe VALUES (2, ''synthetic product'')',
        'CREATE TABLE product.rejected_probe (id integer)',
        'ALTER TABLE auth.existing_probe ADD COLUMN rejected text'
    ]
    LOOP
        BEGIN
            EXECUTE statement;
            RAISE EXCEPTION 'expected SQLSTATE 42501: %', statement;
        EXCEPTION WHEN insufficient_privilege THEN
            RAISE NOTICE 'PASS SQLSTATE 42501: %', statement;
        END;
    END LOOP;
END
$$;
