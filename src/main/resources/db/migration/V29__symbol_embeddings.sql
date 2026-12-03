-- S5.11b: symbol vectors keyed by embed text and model; code vectors live with the code (G11).
ALTER TABLE symbols ADD COLUMN embed_key TEXT;
CREATE INDEX symbols_embed_key_idx ON symbols (embed_key);
CREATE TABLE symbol_embeddings (
    embed_key TEXT    NOT NULL,
    model     TEXT    NOT NULL,
    dims      INT     NOT NULL,
    vec       vector  NOT NULL,
    PRIMARY KEY (embed_key, model)
);
