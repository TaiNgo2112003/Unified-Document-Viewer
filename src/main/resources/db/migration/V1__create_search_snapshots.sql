CREATE TABLE search_snapshot (
    id UUID PRIMARY KEY,
    request_id UUID NOT NULL UNIQUE,
    vin VARCHAR(17) NOT NULL CHECK (vin ~ '^[A-HJ-NPR-Z0-9]{17}$'),
    status VARCHAR(12) NOT NULL CHECK (status IN ('COMPLETE', 'PARTIAL', 'FAILED')),
    searched_at TIMESTAMPTZ NOT NULL,
    duration_ms BIGINT NOT NULL CHECK (duration_ms >= 0)
);

CREATE INDEX search_snapshot_vin_searched_at_idx
    ON search_snapshot (vin, searched_at DESC);

CREATE TABLE source_result (
    search_id UUID NOT NULL REFERENCES search_snapshot(id),
    source VARCHAR(10) NOT NULL CHECK (source IN ('SALES', 'SERVICE')),
    status VARCHAR(10) NOT NULL CHECK (status IN ('SUCCESS', 'TIMEOUT', 'ERROR')),
    error_code VARCHAR(40),
    document_count INTEGER NOT NULL CHECK (document_count >= 0),
    duration_ms BIGINT NOT NULL CHECK (duration_ms >= 0),
    PRIMARY KEY (search_id, source),
    CHECK (
        (status = 'SUCCESS' AND error_code IS NULL)
        OR (status IN ('TIMEOUT', 'ERROR') AND error_code IS NOT NULL AND document_count = 0)
    )
);

CREATE TABLE document_snapshot (
    search_id UUID NOT NULL,
    source VARCHAR(10) NOT NULL,
    source_document_id TEXT NOT NULL CHECK (length(btrim(source_document_id)) > 0),
    title TEXT NOT NULL CHECK (length(btrim(title)) > 0),
    type VARCHAR(40) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (search_id, source, source_document_id),
    FOREIGN KEY (search_id, source) REFERENCES source_result(search_id, source)
);
