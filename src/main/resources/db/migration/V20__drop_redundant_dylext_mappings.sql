-- The 'dylext' provider's external id IS symbols.id; one mapping row per symbol only cost write throughput (specs/S2.7).
DELETE FROM provider_mappings WHERE provider = 'dylext';
