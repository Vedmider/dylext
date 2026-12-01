-- symbol_uri stored as first-class identity (generated, so it can never disagree with its row) + provider mappings (specs/S2.7).
ALTER TABLE symbols ADD COLUMN symbol_uri TEXT
    GENERATED ALWAYS AS ('repo://' || repo || '/' || file_path || '#' || symbol_path) STORED;
CREATE UNIQUE INDEX symbols_symbol_uri_idx ON symbols (symbol_uri);

CREATE TABLE provider_mappings (
    provider    TEXT NOT NULL,
    external_id TEXT NOT NULL,
    symbol_uri  TEXT NOT NULL REFERENCES symbols (symbol_uri) ON DELETE CASCADE,
    PRIMARY KEY (provider, external_id)
);
CREATE INDEX provider_mappings_uri_idx ON provider_mappings (symbol_uri);
INSERT INTO provider_mappings (provider, external_id, symbol_uri) SELECT 'dylext', id, symbol_uri FROM symbols;
