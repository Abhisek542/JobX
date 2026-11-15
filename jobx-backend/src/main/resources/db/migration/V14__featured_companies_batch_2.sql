-- V14: featured batch 2 (docs/add-missing-companies-plan.md, "Batch 2", PR 8).
--
-- Two companies join the curated "Choose companies" list, each on a source
-- added for it in the same change:
--   * NTT DATA  - SUCCESSFACTORS, the career site's own hostname;
--   * Cognizant - COGNIZANT, the country it is narrowed to (IN).
-- The third link in that batch (Deloitte USI, AI&E filter) is the board V12
-- already features, so it needs no row.
--
-- Same upsert as V12: a new row has no watchers and costs nothing until
-- someone picks it; an existing row is flagged and given its display name,
-- and every other column is left alone.
--
-- CASE MATTERS: the SuccessFactors host is lower-case, the Cognizant country
-- upper-case, as BoardTokens canonicalises them.

INSERT INTO companies (id, ats_platform, board_token, display_name, created_at, featured)
VALUES
    (gen_random_uuid(), 'SUCCESSFACTORS', 'careers-inc.nttdata.com', 'NTT DATA',  NOW(), true),
    (gen_random_uuid(), 'COGNIZANT',      'IN',                      'Cognizant', NOW(), true)

ON CONFLICT (ats_platform, board_token) DO UPDATE
    SET featured     = true,
        display_name = EXCLUDED.display_name;
