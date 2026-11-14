-- V12: featured companies, the curated list beta users choose from.
--
-- For the beta, users watch only companies we have checked by hand: live,
-- the right company, India roles, posting often enough to survive the 6-day
-- job TTL, and fetching cleanly in Jobx (beta-company-list.md). This
-- migration marks that list. Nothing reads the flag yet; the "Choose
-- companies" picker, the catalog endpoint and the curated-mode gates come
-- with the rest of the beta plan.
--
-- It carries two lists:
--   * the 22 companies from beta-company-list.md, "The list";
--   * featured batch 1 (docs/add-missing-companies-plan.md, PR 5): PwC plus
--     the sources PRs 1, 2 and 4 added. Persistent is not here: PR 3 stopped
--     at its recon gate (Zwayam sits behind a bot wall).
--
-- The upsert works on any database. On a fresh one it inserts the rows, and
-- they have no watchers, which is a supported state: FetchScheduler only polls
-- companies with an ACTIVE watch, so a listed company costs nothing until
-- someone picks it. Where a board already exists it is flagged and given its
-- proper display name (Grow -> Groww, cred -> CRED, paytm -> Paytm, ...);
-- every other column, fetch health included, is left alone.
--
-- CASE MATTERS. Tokens are copied exactly from live rows and the fetchers'
-- canonical forms: Lever and Ashby 404 on the wrong case ("Sprinto",
-- "Aspora"), Amazon's country is upper-case, Capgemini's site code and the
-- Avature host/portal are lower-case.
--
-- Taking a company off the list later is
--   UPDATE companies SET featured = false WHERE ats_platform = ... AND board_token = ...;

ALTER TABLE companies ADD COLUMN featured BOOLEAN NOT NULL DEFAULT false;

INSERT INTO companies (id, ats_platform, board_token, display_name, created_at, featured)
VALUES
    -- The beta list (22) ------------------------------------------------------

    -- SMARTRECRUITERS
    (gen_random_uuid(), 'SMARTRECRUITERS', 'PHONEPELIMITED',                   'PhonePe',      NOW(), true),
    (gen_random_uuid(), 'SMARTRECRUITERS', 'Freshworks',                       'Freshworks',   NOW(), true),
    (gen_random_uuid(), 'SMARTRECRUITERS', 'BoschGroup',                       'Bosch',        NOW(), true),

    -- WORKDAY
    (gen_random_uuid(), 'WORKDAY',         'accenture/wd103/AccentureCareers', 'Accenture',    NOW(), true),

    -- LEVER  (Sprinto is capital-S; lowercase 404s)
    (gen_random_uuid(), 'LEVER',           'paytm',                            'Paytm',        NOW(), true),
    (gen_random_uuid(), 'LEVER',           'meesho',                           'Meesho',       NOW(), true),
    (gen_random_uuid(), 'LEVER',           'cred',                             'CRED',         NOW(), true),
    (gen_random_uuid(), 'LEVER',           'zeta',                             'Zeta',         NOW(), true),
    (gen_random_uuid(), 'LEVER',           'Sprinto',                          'Sprinto',      NOW(), true),
    (gen_random_uuid(), 'LEVER',           'fampay',                           'FamPay',       NOW(), true),
    (gen_random_uuid(), 'LEVER',           'mindtickle',                       'MindTickle',   NOW(), true),
    (gen_random_uuid(), 'LEVER',           'netomi',                           'Netomi',       NOW(), true),

    -- GREENHOUSE
    (gen_random_uuid(), 'GREENHOUSE',      'razorpaysoftwareprivatelimited',   'Razorpay',     NOW(), true),
    (gen_random_uuid(), 'GREENHOUSE',      'groww',                            'Groww',        NOW(), true),
    (gen_random_uuid(), 'GREENHOUSE',      'gitlab',                           'GitLab',       NOW(), true),
    (gen_random_uuid(), 'GREENHOUSE',      'mixpanel',                         'Mixpanel',     NOW(), true),
    (gen_random_uuid(), 'GREENHOUSE',      'crunchyroll',                      'Crunchyroll',  NOW(), true),
    (gen_random_uuid(), 'GREENHOUSE',      'thoughtworks',                     'Thoughtworks', NOW(), true),

    -- WORKABLE
    (gen_random_uuid(), 'WORKABLE',        'apna',                             'Apna',         NOW(), true),

    -- ASHBY  (Aspora is capital-A; lowercase 404s)
    (gen_random_uuid(), 'ASHBY',           'atlan',                            'Atlan',        NOW(), true),
    (gen_random_uuid(), 'ASHBY',           'Aspora',                           'Aspora',       NOW(), true),
    (gen_random_uuid(), 'ASHBY',           'notion',                           'Notion',       NOW(), true),

    -- Featured batch 1 (add-missing-companies PR 5) ---------------------------
    -- PwC and Amazon are large boards (like Accenture): their feed leans on the
    -- user's location and role filters.

    (gen_random_uuid(), 'WORKDAY',         'pwc/wd3/Global_Experienced_Careers', 'PwC',        NOW(), true),
    (gen_random_uuid(), 'AMAZON',          'IND',                              'Amazon',       NOW(), true),
    (gen_random_uuid(), 'CAPGEMINI',       'in-en',                            'Capgemini',    NOW(), true),
    (gen_random_uuid(), 'AVATURE',         'usijobs.deloitte.com/careersusi',  'Deloitte USI', NOW(), true)

ON CONFLICT (ats_platform, board_token) DO UPDATE
    SET featured     = true,
        display_name = EXCLUDED.display_name;
