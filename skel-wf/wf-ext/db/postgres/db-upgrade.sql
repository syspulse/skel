-- ============================================================================
-- wf-ext schema upgrade: add JsonSchema fields to workflow_schema / workflow_config
--   workflow_schema.schema     (jsonb)  -- JsonSchema of the workflow config (like detector_schema.schema)
--   workflow_schema.ui_schema  (jsonb)  -- UI hints for the schema         (like detector_schema.ui_schema)
--   workflow_config.config     (jsonb)  -- config values per the schema    (like detector.config)
--
-- All columns are NULLABLE / not mandatory: existing rows keep NULL and the code reads NULL as None.
-- Run once against an EXISTING database (fresh installs already get these columns from CREATE TABLE).
-- Idempotent: ADD COLUMN IF NOT EXISTS.
--
-- RUN AS THE TABLE OWNER (DB_USER). ALTER TABLE requires ownership; GRANT is not enough. Tables created
-- by WorkflowStoreDB (or by the fixed db-create.sql) are owned by DB_USER, so this works. If you hit
-- "ERROR: must be owner of table ...", the tables were created by another role (e.g. an old db-create.sql
-- run as the postgres superuser). Fix once AS SUPERUSER (e.g. skel-db/db-sql-root.sh, which passes DB_USER):
--   ALTER TABLE workflow_schema OWNER TO :"DB_USER";
--   ALTER TABLE workflow_config OWNER TO :"DB_USER";
--   ALTER TABLE workflow_graf   OWNER TO :"DB_USER";
-- then re-run this script as DB_USER.
-- ============================================================================

ALTER TABLE workflow_schema ADD COLUMN IF NOT EXISTS schema    JSONB;
ALTER TABLE workflow_schema ADD COLUMN IF NOT EXISTS ui_schema JSONB;

ALTER TABLE workflow_config ADD COLUMN IF NOT EXISTS config    JSONB;

-- IDs: WorkflowStoreDB INSERTs omit `id` (RETURNING from BIGSERIAL `{table}_id_seq`). Tables
-- created with BIGINT PRIMARY KEY and no DEFAULT get id=NULL (23502). Attach sequences for every
-- entity WorkflowStoreDB writes that way: workflow_schema / workflow_config / workflow_graf, and
-- detector / detector_schema when those external tables exist.
CREATE SEQUENCE IF NOT EXISTS workflow_schema_id_seq;
CREATE SEQUENCE IF NOT EXISTS workflow_config_id_seq;
CREATE SEQUENCE IF NOT EXISTS workflow_graf_id_seq;

ALTER TABLE workflow_schema ALTER COLUMN id SET DEFAULT nextval('workflow_schema_id_seq');
ALTER TABLE workflow_config ALTER COLUMN id SET DEFAULT nextval('workflow_config_id_seq');
ALTER TABLE workflow_graf   ALTER COLUMN id SET DEFAULT nextval('workflow_graf_id_seq');

ALTER SEQUENCE workflow_schema_id_seq OWNED BY workflow_schema.id;
ALTER SEQUENCE workflow_config_id_seq OWNED BY workflow_config.id;
ALTER SEQUENCE workflow_graf_id_seq   OWNED BY workflow_graf.id;

SELECT setval('workflow_schema_id_seq', COALESCE((SELECT MAX(id) FROM workflow_schema), 1),
              (SELECT MAX(id) FROM workflow_schema) IS NOT NULL);
SELECT setval('workflow_config_id_seq', COALESCE((SELECT MAX(id) FROM workflow_config), 1),
              (SELECT MAX(id) FROM workflow_config) IS NOT NULL);
SELECT setval('workflow_graf_id_seq', COALESCE((SELECT MAX(id) FROM workflow_graf), 1),
              (SELECT MAX(id) FROM workflow_graf) IS NOT NULL);

DO $$
BEGIN
  IF to_regclass('public.detector_schema') IS NOT NULL THEN
    CREATE SEQUENCE IF NOT EXISTS detector_schema_id_seq;
    ALTER TABLE detector_schema ALTER COLUMN id SET DEFAULT nextval('detector_schema_id_seq');
    ALTER SEQUENCE detector_schema_id_seq OWNED BY detector_schema.id;
    PERFORM setval('detector_schema_id_seq', COALESCE((SELECT MAX(id) FROM detector_schema), 1),
                   (SELECT MAX(id) FROM detector_schema) IS NOT NULL);
  END IF;
  IF to_regclass('public.detector') IS NOT NULL THEN
    CREATE SEQUENCE IF NOT EXISTS detector_id_seq;
    ALTER TABLE detector ALTER COLUMN id SET DEFAULT nextval('detector_id_seq');
    ALTER SEQUENCE detector_id_seq OWNED BY detector.id;
    PERFORM setval('detector_id_seq', COALESCE((SELECT MAX(id) FROM detector), 1),
                   (SELECT MAX(id) FROM detector) IS NOT NULL);
  END IF;
END $$;
