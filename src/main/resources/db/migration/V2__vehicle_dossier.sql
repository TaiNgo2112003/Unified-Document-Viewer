ALTER TABLE search_snapshot ADD COLUMN dossier JSONB;
ALTER TABLE source_result DROP CONSTRAINT source_result_source_check;
ALTER TABLE source_result ADD CONSTRAINT source_result_source_check
    CHECK (source IN ('SALES', 'SERVICE', 'REGISTRY'));
