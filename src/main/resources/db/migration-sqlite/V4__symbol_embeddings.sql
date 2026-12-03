-- S5.11b: symbol vectors keyed by embed text and model; int8-quantized (vec * scale = value).
ALTER TABLE symbols ADD COLUMN embed_key TEXT;
CREATE INDEX symbols_embed_key_idx ON symbols (embed_key);
CREATE TABLE symbol_embeddings (
    embed_key TEXT    NOT NULL,
    model     TEXT    NOT NULL,
    dims      INTEGER NOT NULL,
    vec       BLOB    NOT NULL,
    scale     REAL    NOT NULL,
    PRIMARY KEY (embed_key, model)
);
