package com.jobx.resolve;

import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.BoardTokens;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognises ATS boards inside a blob of text — a URL the user pasted, or the
 * whole HTML of a careers page.
 *
 * This is the deterministic half of add-company resolution and the only half
 * that can recover a token nobody would guess: Razorpay's careers page links to
 * {@code job-boards.greenhouse.io/razorpaysoftwareprivatelimited}, verified
 * live. Reading it off the page is exactly what CLAUDE.md means by "read the
 * token from the real careers URL, never guess it from the company name".
 *
 * Two things learned from live pages shape the patterns below:
 *
 *  - REGIONAL HOSTS ARE NOT OPTIONAL. Groww's careers page links to
 *    {@code job-boards.eu.greenhouse.io/groww}; a pattern anchored on
 *    {@code boards.greenhouse.io} finds nothing on the second company tested.
 *  - A PAGE CAN NAME THE PLATFORM WITHOUT NAMING THE BOARD. Atlan's careers
 *    page mentions {@code *.ashbyhq.com} only in a Content-Security-Policy
 *    header, because the board itself is rendered by JavaScript. That is not a
 *    token, but it is worth a great deal: {@link #platformHint} returns it, and
 *    it narrows slug probing from five platforms to one.
 *
 * The API hosts are matched as well as the public ones, so a URL copied out of
 * this project's own docs or a browser network tab resolves too.
 */
public final class AtsUrlParser {

    private AtsUrlParser() {
    }

    /** A board token: starts alphanumeric, then the punctuation ATS slugs actually use. */
    private static final String TOKEN = "([A-Za-z0-9][A-Za-z0-9._-]{0,99})";

    /**
     * A token that lives in a hostname — one DNS label, the same definition
     * {@link BoardTokens} enforces in the fetchers. The lookbehind stops a match
     * starting mid-host: without it {@code a.b.bamboohr.com} would yield "b".
     * {@link #TOKEN} is wrong here because it allows dots.
     */
    private static final String LABEL = "(?<![A-Za-z0-9.-])(" + BoardTokens.SUBDOMAIN_LABEL + ")";

    /** What may follow an Avature portal name: the end of the path segment, never more name. */
    private static final String PORTAL_END = "(?=[/?#\"'\\s<]|$)";

    /** Workday's {@code /en-US/} segment, which sits between the host and the site name. */
    private static final Pattern LOCALE = Pattern.compile("[a-z]{2}-[a-z]{2}", Pattern.CASE_INSENSITIVE);

    /**
     * Path or subdomain segments that are never a company's board token. Without
     * this, {@code apply.workable.com/...} yields the token "apply" and
     * {@code boards.greenhouse.io/embed/job_board} yields "embed".
     */
    private static final Set<String> RESERVED = Set.of(
            "embed", "api", "apply", "jobs", "job", "careers", "career", "search",
            "job_board", "job-board", "posting-api", "postings", "widget", "accounts",
            "companies", "boards", "www", "static", "assets", "cdn", "images", "img",
            "css", "js", "help", "blog", "resources", "support", "docs", "status",
            "v0", "v1", "v2", "v3", "index.html", "favicon.ico", "robots.txt",
            "app", "platform", "ats", "board", "wday");

    /**
     * One way a URL names a board: the pattern, and how to read the token out of
     * a match. Most platforms carry the token in group 1; Workday needs three
     * groups to build {@code tenant/wdN/site}, which is why this isn't just a
     * Pattern. The token function returns null to reject a match.
     */
    private record Rule(Pattern pattern, Function<Matcher, String> token) {
    }

    /**
     * Ordered per platform, most specific (API) form first, so
     * {@code api.lever.co/v0/postings/fampay} yields "fampay" and not "v0".
     */
    private static final Map<AtsPlatform, List<Rule>> PATTERNS = new LinkedHashMap<>();

    static {
        PATTERNS.put(AtsPlatform.GREENHOUSE, rules(
                "boards-api\\.greenhouse\\.io/v[0-9]+/boards/" + TOKEN,
                // The embed form carries the token in a query parameter, not a path segment
                "(?:job-)?boards(?:\\.[a-z]{2})?\\.greenhouse\\.io/embed/job_board\\?(?:[^\"\\s]*&(?:amp;)?)?for=" + TOKEN,
                "(?:job-)?boards(?:\\.[a-z]{2})?\\.greenhouse\\.io/" + TOKEN));

        PATTERNS.put(AtsPlatform.LEVER, rules(
                "api\\.lever\\.co/v[0-9]+/postings/" + TOKEN,
                "jobs(?:\\.[a-z]{2})?\\.lever\\.co/" + TOKEN));

        PATTERNS.put(AtsPlatform.ASHBY, rules(
                "api\\.ashbyhq\\.com/posting-api/job-board/" + TOKEN,
                "jobs\\.ashbyhq\\.com/" + TOKEN));

        PATTERNS.put(AtsPlatform.WORKABLE, rules(
                "apply\\.workable\\.com/api/v[0-9]+/(?:widget/)?accounts/" + TOKEN,
                "apply\\.workable\\.com/" + TOKEN,
                // Legacy per-company subdomain. RESERVED keeps apply/help/www out.
                TOKEN + "\\.workable\\.com"));

        PATTERNS.put(AtsPlatform.SMARTRECRUITERS, rules(
                "api\\.smartrecruiters\\.com/v[0-9]+/companies/" + TOKEN,
                "(?:jobs|careers)\\.smartrecruiters\\.com/" + TOKEN));

        // Next-wave platforms: recognised so the resolver can name them; each
        // becomes watchable only when its fetcher ships (new-ats-add.md).

        // Public site, the wday/cxs API form, and any of them with a locale
        // segment: salesforce.wd12.myworkdayjobs.com/en-US/External_Career_Site
        PATTERNS.put(AtsPlatform.WORKDAY, List.of(new Rule(Pattern.compile(
                LABEL + "\\.(wd[0-9]{1,3})\\.myworkdayjobs\\.com/"
                        + "(?:wday/cxs/" + BoardTokens.SUBDOMAIN_LABEL + "/)?"
                        + "(?:[a-z]{2}-[a-z]{2}/)?"
                        + "([A-Za-z0-9_-]{1,100})",
                Pattern.CASE_INSENSITIVE), AtsUrlParser::workdayToken)));

        PATTERNS.put(AtsPlatform.RIPPLING, rules(
                "api\\.rippling\\.com/platform/api/ats/v[0-9]+/board/" + TOKEN,
                "ats\\.rippling\\.com/api/v[0-9]+/board/" + TOKEN,
                "ats\\.rippling\\.com/" + TOKEN));

        PATTERNS.put(AtsPlatform.BAMBOOHR, hostRules(LABEL + "\\.bamboohr\\.com/(?:careers|jobs)"));

        PATTERNS.put(AtsPlatform.JOBVITE, rules("jobs\\.jobvite\\.com/" + TOKEN));

        PATTERNS.put(AtsPlatform.JAZZHR, hostRules(LABEL + "\\.applytojob\\.com"));

        // The token is the whole label, e.g. careers-acme.icims.com -> "careers-acme"
        PATTERNS.put(AtsPlatform.ICIMS, hostRules(LABEL + "\\.icims\\.com/jobs"));

        PATTERNS.put(AtsPlatform.GUSTO, rules("jobs\\.gusto\\.com/boards/" + TOKEN));

        // An Avature portal on Avature's own domain, with or without the locale
        // segment: deloitteus.avature.net/en_US/careers -> "deloitteus.avature.net/careers".
        // Portals on a customer's own domain (usijobs.deloitte.com) carry no
        // Avature host at all; see avatureFingerprint.
        PATTERNS.put(AtsPlatform.AVATURE, List.of(new Rule(Pattern.compile(
                LABEL + "\\.avature\\.net/(?:[a-z]{2}_[a-z]{2}/)?(" + BoardTokens.AVATURE_PORTAL + ")"
                        + PORTAL_END,
                Pattern.CASE_INSENSITIVE),
                m -> avatureToken(m.group(1) + ".avature.net", m.group(2)))));
        // Single-company sources, not ATSes. The token is the country the search
        // is narrowed to, read off the company's own search URL.

        // amazon.jobs/en/search?base_query=&loc_query=India&country=IND, also
        // country[]=IND / country%5B%5D=IND. Upper-cased, as amazon.jobs spells it.
        PATTERNS.put(AtsPlatform.AMAZON, caseRules(true,
                "(?<![A-Za-z0-9-])amazon\\.jobs/[^\\s\"'<>]*?[?&](?:amp;)?country(?:%5B%5D|\\[\\])?=([A-Za-z]{3})(?![A-Za-z])"));

        // capgemini.com/in-en/careers/..., and the job-search API it calls.
        PATTERNS.put(AtsPlatform.CAPGEMINI, caseRules(false,
                "cg-jobstream-api\\.azurewebsites\\.net/api/job-search\\?[^\\s\"'<>]*?country_code=([a-z]{2}-[a-z]{2})(?![a-z])",
                "(?<![A-Za-z0-9-])capgemini\\.com/([a-z]{2}-[a-z]{2})/careers"));

        // careers.cognizant.com/india-en/... -> "IN". Only sites BoardTokens knows
        // map to a country; any other site is left unrecognised.
        PATTERNS.put(AtsPlatform.COGNIZANT, List.of(new Rule(Pattern.compile(
                "(?<![A-Za-z0-9-])careers\\.cognizant\\.com/([a-z]+-[a-z]{2})(?=[/?#\"'\\s<]|$)",
                Pattern.CASE_INSENSITIVE),
                m -> BoardTokens.cognizantCountryForSite(m.group(1))
                        .map(BoardTokens.CognizantCountry::code)
                        .orElse(null))));
    }

    /**
     * What every SuccessFactors Recruiting Marketing page runs on load
     * ({@code j2w.init({...})}; "j2w" is jobs2web, the product's old name).
     * Verified on careers-inc.nttdata.com 2026-11-15.
     */
    private static final Pattern SUCCESSFACTORS_INIT = Pattern.compile("\\bj2w\\.init\\(\\s*\\{");

    /** The page's canonical link, which names the site's own host. */
    private static final Pattern CANONICAL_HOST = Pattern.compile(
            "<link\\s+rel=\"canonical\"\\s+href=\"https://((?:" + BoardTokens.SUBDOMAIN_LABEL
                    + "\\.)+[a-z][a-z0-9-]{0,62})[/\"]",
            Pattern.CASE_INSENSITIVE);

    /**
     * The meta tag every Avature portal page carries, naming its own portal
     * path: {@code <meta name="avature.portal.urlPath" content="careersUSI"/>}.
     * Verified on usijobs.deloitte.com 2026-11-14.
     */
    private static final Pattern AVATURE_PORTAL_META = Pattern.compile(
            "<meta\\s+name=\"avature\\.portal\\.urlPath\"\\s+content=\"(" + BoardTokens.AVATURE_PORTAL + ")\"",
            Pattern.CASE_INSENSITIVE);

    /** Portal paths that are Avature plumbing, never a career portal. */
    private static final Set<String> AVATURE_RESERVED = Set.of("portal", "sitemap", "favicon", "robots");

    /**
     * Bare host mentions — enough to name the platform, never enough to name the
     * board. Insertion-ordered so the answer is stable when a page mentions two.
     * The next-wave hints are deliberately narrow: a page that merely uses
     * Rippling or Gusto for payroll must not be read as hosting its board there.
     */
    private static final Map<AtsPlatform, Pattern> HOST_HINTS = new LinkedHashMap<>();

    static {
        hint(AtsPlatform.GREENHOUSE, "greenhouse\\.io");
        hint(AtsPlatform.LEVER, "lever\\.co");
        hint(AtsPlatform.ASHBY, "ashbyhq\\.com");
        hint(AtsPlatform.WORKABLE, "workable\\.com");
        hint(AtsPlatform.SMARTRECRUITERS, "smartrecruiters\\.com");
        hint(AtsPlatform.WORKDAY, "myworkdayjobs\\.com");
        hint(AtsPlatform.RIPPLING, "ats\\.rippling\\.com");
        hint(AtsPlatform.BAMBOOHR, "bamboohr\\.com/careers");
        hint(AtsPlatform.JOBVITE, "jobs\\.jobvite\\.com");
        hint(AtsPlatform.JAZZHR, "applytojob\\.com");
        hint(AtsPlatform.ICIMS, "icims\\.com/jobs");
        // Avature's own host, or its portal meta tags on a customer's domain.
        hint(AtsPlatform.AVATURE, "avature\\.net|avature\\.portal\\.");
        hint(AtsPlatform.GUSTO, "jobs\\.gusto\\.com");
        // A SuccessFactors career site's own scripts, on the customer's domain.
        hint(AtsPlatform.SUCCESSFACTORS, "\\bj2w\\.init\\(|jobs2web\\.com");
        // Last: on their own these name the company, not a board, and a page
        // that also mentions a real ATS should be read as that ATS.
        hint(AtsPlatform.AMAZON, "(?<![A-Za-z0-9-])amazon\\.jobs");
        hint(AtsPlatform.CAPGEMINI, "cg-jobstream-api\\.azurewebsites\\.net");
        hint(AtsPlatform.COGNIZANT, "(?<![A-Za-z0-9-])careers\\.cognizant\\.com");
    }

    private static void hint(AtsPlatform platform, String regex) {
        HOST_HINTS.put(platform, Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
    }

    /** Rules whose token is a path segment in group 1. */
    private static List<Rule> rules(String... regexes) {
        List<Rule> compiled = new ArrayList<>(regexes.length);
        for (String regex : regexes) {
            compiled.add(new Rule(Pattern.compile(regex, Pattern.CASE_INSENSITIVE),
                    m -> cleanToken(m.group(1))));
        }
        return List.copyOf(compiled);
    }

    /** Rules whose token is a subdomain in group 1 — lower-cased, as hostnames are. */
    private static List<Rule> hostRules(String... regexes) {
        List<Rule> compiled = new ArrayList<>(regexes.length);
        for (String regex : regexes) {
            compiled.add(new Rule(Pattern.compile(regex, Pattern.CASE_INSENSITIVE), m -> {
                String label = m.group(1).toLowerCase(Locale.ROOT);
                return RESERVED.contains(label) ? null : label;
            }));
        }
        return List.copyOf(compiled);
    }

    /** Rules whose whole token is group 1, case-normalised one way or the other. */
    private static List<Rule> caseRules(boolean upper, String... regexes) {
        List<Rule> compiled = new ArrayList<>(regexes.length);
        for (String regex : regexes) {
            compiled.add(new Rule(Pattern.compile(regex, Pattern.CASE_INSENSITIVE), m -> upper
                    ? m.group(1).toUpperCase(Locale.ROOT)
                    : m.group(1).toLowerCase(Locale.ROOT)));
        }
        return List.copyOf(compiled);
    }

    /** {@code tenant/wdN/site}, or null when the match isn't really a board. */
    private static String workdayToken(Matcher m) {
        String tenant = m.group(1);
        String site = m.group(3);
        // The site is checked against "wday" only, not RESERVED: real Workday
        // site names include "Careers" and "External", which RESERVED would drop.
        if (RESERVED.contains(tenant.toLowerCase(Locale.ROOT))
                || site.equalsIgnoreCase("wday")
                // host/en-US with no site after it: the locale is not the site
                || LOCALE.matcher(site).matches()) {
            return null;
        }
        try {
            return BoardTokens.WorkdayToken.parse(tenant + "/" + m.group(2) + "/" + site).token();
        } catch (AtsFetchException e) {
            return null;
        }
    }

    /** {@code host/portal} in canonical form, or null when either part isn't usable. */
    private static String avatureToken(String host, String portal) {
        if (AVATURE_RESERVED.contains(portal.toLowerCase(Locale.ROOT))
                || host.toLowerCase(Locale.ROOT).startsWith("www.")) {
            return null;
        }
        try {
            return BoardTokens.AvatureToken.parse(host + "/" + portal).token();
        } catch (AtsFetchException e) {
            return null;
        }
    }

    /**
     * An Avature portal on the customer's own domain. The URL alone can't say
     * it is Avature ({@code usijobs.deloitte.com/en_US/careersUSI}), so this
     * needs the page itself: the {@code avature.portal.urlPath} meta tag names
     * the portal, and the page's own absolute links to that portal name the
     * host. Both are required — a page that merely links to an Avature portal
     * elsewhere carries no meta tag, and a meta tag with no matching link can't
     * name a host. The most-linked host wins.
     */
    private static void avatureFingerprint(String text, Map<BoardRef, Integer> hits) {
        Matcher meta = AVATURE_PORTAL_META.matcher(text);
        if (!meta.find()) {
            return;
        }
        String portal = meta.group(1);
        Pattern link = Pattern.compile(
                "https?://((?:" + BoardTokens.SUBDOMAIN_LABEL + "\\.)+[a-z][a-z0-9-]{0,62})"
                        + "/(?:[a-z]{2}_[a-z]{2}/)?" + Pattern.quote(portal) + PORTAL_END,
                Pattern.CASE_INSENSITIVE);
        Map<String, Integer> hosts = new LinkedHashMap<>();
        Matcher m = link.matcher(text);
        while (m.find()) {
            hosts.merge(m.group(1).toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        hosts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .ifPresent(best -> {
                    String token = avatureToken(best.getKey(), portal);
                    if (token != null) {
                        hits.merge(new BoardRef(AtsPlatform.AVATURE, token), best.getValue(), Integer::sum);
                    }
                });
    }

    /**
     * A SuccessFactors career site on the customer's own domain. As with
     * Avature, the URL alone can't say it ({@code careers-inc.nttdata.com/go/…}),
     * so this needs the page: the {@code j2w.init} call names the platform and
     * the page's canonical link names the host. Both are required.
     */
    private static void successFactorsFingerprint(String text, Map<BoardRef, Integer> hits) {
        if (!SUCCESSFACTORS_INIT.matcher(text).find()) {
            return;
        }
        Matcher canonical = CANONICAL_HOST.matcher(text);
        if (!canonical.find()) {
            return;
        }
        String host = canonical.group(1).toLowerCase(Locale.ROOT);
        try {
            hits.merge(new BoardRef(AtsPlatform.SUCCESSFACTORS, BoardTokens.requireHostname(host)), 1, Integer::sum);
        } catch (AtsFetchException ignored) {
            // not a usable hostname
        }
    }

    /**
     * The board a single URL points at, if any. Tolerates a bare host with no
     * scheme, which is what users paste about half the time.
     */
    public static Optional<BoardRef> parse(String url) {
        if (url == null || url.isBlank()) {
            return Optional.empty();
        }
        return findAll(url).stream().findFirst();
    }

    /**
     * Every distinct board referenced in a blob of text, most-referenced first.
     *
     * Frequency is the ranking signal on purpose: a careers page links its own
     * board from the nav, the hero button and the footer (Groww's links it three
     * times), while an incidental mention of some other company's board appears
     * once. Deliberately scans raw text rather than a parsed DOM — on Razorpay's
     * page the token sits in an {@code href}, but ATS links just as often live
     * inside an inline script or a JSON island that a walk over anchors misses.
     */
    public static List<BoardRef> findAll(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        Map<BoardRef, Integer> hits = new LinkedHashMap<>();
        for (Map.Entry<AtsPlatform, List<Rule>> entry : PATTERNS.entrySet()) {
            for (Rule rule : entry.getValue()) {
                Matcher matcher = rule.pattern().matcher(text);
                while (matcher.find()) {
                    String token = rule.token().apply(matcher);
                    if (token == null) {
                        continue;
                    }
                    hits.merge(new BoardRef(entry.getKey(), token), 1, Integer::sum);
                }
            }
        }
        avatureFingerprint(text, hits);
        successFactorsFingerprint(text, hits);

        return hits.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .map(Map.Entry::getKey)
                .toList();
    }

    /**
     * The platform a page is on when the token could not be read — a board
     * rendered client-side, or a host named only in a CSP header. Callers use it
     * to narrow slug probing; it is never enough to add a company by itself.
     */
    public static Optional<AtsPlatform> platformHint(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        for (Map.Entry<AtsPlatform, Pattern> entry : HOST_HINTS.entrySet()) {
            if (entry.getValue().matcher(text).find()) {
                return Optional.of(entry.getKey());
            }
        }
        return Optional.empty();
    }

    /** The public board page for a resolved board — shown on the confirmation card. */
    public static String boardUrl(AtsPlatform platform, String token) {
        return switch (platform) {
            case GREENHOUSE -> "https://job-boards.greenhouse.io/" + token;
            case LEVER -> "https://jobs.lever.co/" + token;
            case ASHBY -> "https://jobs.ashbyhq.com/" + token;
            case WORKABLE -> "https://apply.workable.com/" + token;
            case SMARTRECRUITERS -> "https://jobs.smartrecruiters.com/" + token;
            case WORKDAY -> workdayBoardUrl(token);
            case RIPPLING -> "https://ats.rippling.com/" + token;
            case BAMBOOHR -> "https://" + token + ".bamboohr.com/careers";
            case JOBVITE -> "https://jobs.jobvite.com/" + token;
            case JAZZHR -> "https://" + token + ".applytojob.com/apply";
            case ICIMS -> "https://" + token + ".icims.com/jobs";
            case GUSTO -> "https://jobs.gusto.com/boards/" + token;
            case AVATURE -> avatureBoardUrl(token);
            case AMAZON -> "https://www.amazon.jobs/en/search?country=" + token;
            case CAPGEMINI -> "https://www.capgemini.com/" + token + "/careers/join-capgemini/job-search/";
            case SUCCESSFACTORS -> "https://" + token + "/search/";
            case COGNIZANT -> cognizantBoardUrl(token);
            case CUSTOM -> token; // the token is the careers page URL itself
            case UNSUPPORTED -> null;
        };
    }

    private static String workdayBoardUrl(String token) {
        try {
            BoardTokens.WorkdayToken workday = BoardTokens.WorkdayToken.parse(token);
            return "https://" + workday.host() + "/" + workday.site();
        } catch (AtsFetchException e) {
            return null;
        }
    }

    private static String avatureBoardUrl(String token) {
        try {
            BoardTokens.AvatureToken avature = BoardTokens.AvatureToken.parse(token);
            return "https://" + avature.host() + "/" + avature.portal() + "/SearchJobs/";
        } catch (AtsFetchException e) {
            return null;
        }
    }

    private static String cognizantBoardUrl(String token) {
        try {
            BoardTokens.CognizantCountry country = BoardTokens.requireCognizantCountry(token);
            return "https://careers.cognizant.com/" + country.site() + "/jobs/?cname=" + country.name()
                    + "&ccode=" + country.code();
        } catch (AtsFetchException e) {
            return null;
        }
    }

    private static String cleanToken(String raw) {
        if (raw == null) {
            return null;
        }
        // A URL in prose or markup often drags trailing punctuation into the match.
        String token = raw;
        while (!token.isEmpty()
                && (token.endsWith(".") || token.endsWith("-") || token.endsWith("_"))) {
            token = token.substring(0, token.length() - 1);
        }
        if (token.isEmpty() || RESERVED.contains(token.toLowerCase(Locale.ROOT))) {
            return null;
        }
        return token;
    }
}
