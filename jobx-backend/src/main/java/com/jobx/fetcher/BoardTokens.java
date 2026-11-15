package com.jobx.fetcher;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Validation for board tokens that end up in a HOSTNAME rather than a URL path.
 *
 * The first five fetchers put the token in a path on a fixed host, so the worst
 * a hostile token can do is 404. BambooHR, JazzHR, iCIMS and Workday put it in
 * the host itself ({@code {sub}.bamboohr.com}), and POST /watchlist takes
 * {@code boardToken} straight from the user — an unchecked "evil.com#" there is
 * SSRF. So the rule for every host-building fetcher is: validate here before the
 * first request, then build the host as {@code validatedLabel + ".fixedsuffix"},
 * never by concatenating free text.
 *
 * {@link #SUBDOMAIN_LABEL} is shared with {@code AtsUrlParser}, so the parser can
 * never produce a host token the fetcher would reject.
 */
public final class BoardTokens {

    private BoardTokens() {
    }

    /** One DNS label: alphanumeric ends, hyphens inside, at most 63 chars. No group, no anchors. */
    public static final String SUBDOMAIN_LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";

    private static final Pattern LABEL = Pattern.compile(SUBDOMAIN_LABEL, Pattern.CASE_INSENSITIVE);
    // The same shape AtsUrlParser's path TOKEN matches. The leading alphanumeric
    // rules out "." and ".."; no '/', '?', '#', '%' or '@' can appear at all.
    private static final Pattern PATH_SEGMENT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    private static final Pattern WORKDAY_SHARD = Pattern.compile("wd\\d{1,3}", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORKDAY_SITE = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    /** An Avature portal path segment ("careersUSI"). Letter first, so "_cms" and "7" never qualify. */
    public static final String AVATURE_PORTAL = "[A-Za-z][A-Za-z0-9_-]{0,99}";
    private static final Pattern AVATURE_PORTAL_PATTERN = Pattern.compile(AVATURE_PORTAL);
    /** A whole hostname with at least one dot: labels as {@link #SUBDOMAIN_LABEL}, a letter-led TLD. */
    private static final Pattern HOSTNAME = Pattern.compile(
            "(?:" + SUBDOMAIN_LABEL + "\\.)+[a-z][a-z0-9-]{0,62}", Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO3_COUNTRY = Pattern.compile("[A-Za-z]{3}");
    private static final Pattern CAPGEMINI_SITE = Pattern.compile("[A-Za-z]{2}-[A-Za-z]{2}");

    /**
     * Amazon's board token: an ISO 3166 alpha-3 country code, e.g. {@code IND}.
     * It goes into a query parameter on a fixed host, so the check is about
     * asking for the right resource, not about SSRF.
     *
     * @return the code upper-cased, as amazon.jobs spells it
     * @throws AtsFetchException unless the token is exactly three letters
     */
    public static String requireIso3Country(String token) {
        if (token == null || !ISO3_COUNTRY.matcher(token).matches()) {
            throw new AtsFetchException("Board token '" + token + "' is not a three-letter country code");
        }
        return token.toUpperCase(Locale.ROOT);
    }

    /**
     * Capgemini's board token: the country site code from its careers URLs,
     * e.g. {@code in-en} from {@code capgemini.com/in-en/careers}. Query
     * parameter on a fixed host, like Amazon's.
     *
     * @return the code lower-cased, as Capgemini spells it
     * @throws AtsFetchException unless the token is exactly {@code xx-xx}
     */
    public static String requireCapgeminiSite(String token) {
        if (token == null || !CAPGEMINI_SITE.matcher(token).matches()) {
            throw new AtsFetchException("Board token '" + token + "' is not a Capgemini site code like in-en");
        }
        return token.toLowerCase(Locale.ROOT);
    }

    /**
     * A SuccessFactors career site's board token: its whole hostname, e.g.
     * {@code careers-inc.nttdata.com}. Like Avature's host, it is the
     * customer's own domain, so this only guarantees a plain hostname (no
     * port, userinfo, path or IP literal); the fetcher must still send every
     * request through {@code SafeUrlFetcher}.
     *
     * @return the hostname lower-cased
     * @throws AtsFetchException unless the token is a dotted hostname
     */
    public static String requireHostname(String token) {
        if (token == null || token.length() > 253 || !HOSTNAME.matcher(token).matches()) {
            throw new AtsFetchException("Board token '" + token + "' is not a hostname like careers.example.com");
        }
        return token.toLowerCase(Locale.ROOT);
    }

    /**
     * One country Cognizant's careers site can be narrowed to: the site path
     * that serves it and the {@code cname} filter value. Without that filter
     * the India site lists global jobs (verified 2026-11-15).
     */
    public record CognizantCountry(String code, String site, String name) {
    }

    /** Countries checked by hand. Adding one is one row, after checking its site and filter live. */
    private static final Map<String, CognizantCountry> COGNIZANT_COUNTRIES = Map.of(
            "IN", new CognizantCountry("IN", "india-en", "India"));

    /**
     * Cognizant's board token: an ISO-2 country code with a known site, e.g. {@code IN}.
     *
     * @throws AtsFetchException for anything else, so no free text reaches the URL
     */
    public static CognizantCountry requireCognizantCountry(String token) {
        CognizantCountry country = token == null ? null
                : COGNIZANT_COUNTRIES.get(token.trim().toUpperCase(Locale.ROOT));
        if (country == null) {
            throw new AtsFetchException("Board token '" + token + "' is not a Cognizant country Jobx knows (e.g. IN)");
        }
        return country;
    }

    /** The country whose Cognizant site is {@code site} ("india-en"), if Jobx knows it. */
    public static Optional<CognizantCountry> cognizantCountryForSite(String site) {
        return COGNIZANT_COUNTRIES.values().stream()
                .filter(country -> country.site().equalsIgnoreCase(site))
                .findFirst();
    }

    /**
     * For tokens that go into a URL path on a fixed host (Rippling, Jobvite).
     * A path token can't redirect the request to another host, but an
     * unchecked "../x" or "a?b" would still change which resource we ask for.
     *
     * @return the token unchanged — path tokens can be case-sensitive (Rippling's are)
     * @throws AtsFetchException unless the token is one safe path segment
     */
    public static String requirePathSegment(String token) {
        if (token == null || !PATH_SEGMENT.matcher(token).matches()) {
            throw new AtsFetchException("Board token '" + token + "' is not a valid board name");
        }
        return token;
    }

    /**
     * @return the token lower-cased (hostnames are case-insensitive)
     * @throws AtsFetchException when the token is not a single DNS label
     */
    public static String requireSubdomainLabel(String token) {
        if (token == null || !LABEL.matcher(token).matches()) {
            throw new AtsFetchException("Board token '" + token + "' is not a valid subdomain");
        }
        return token.toLowerCase(Locale.ROOT);
    }

    /**
     * Workday's board token. A Workday board is addressed by three things that
     * can't be guessed from one another — the tenant, the data-centre shard and
     * the career-site name — so the token stores all three as
     * {@code tenant/wdN/site}, e.g. {@code salesforce/wd12/External_Career_Site}.
     */
    public record WorkdayToken(String tenant, String shard, String site) {

        /** @throws AtsFetchException unless the token is exactly {@code tenant/wdN/site} */
        public static WorkdayToken parse(String token) {
            if (token == null) {
                throw new AtsFetchException("Workday board token is missing");
            }
            String[] parts = token.split("/", -1);
            if (parts.length != 3
                    || !WORKDAY_SHARD.matcher(parts[1]).matches()
                    || !WORKDAY_SITE.matcher(parts[2]).matches()) {
                throw new AtsFetchException(
                        "Workday board token '" + token + "' is not in the form tenant/wdN/site");
            }
            return new WorkdayToken(requireSubdomainLabel(parts[0]),
                    parts[1].toLowerCase(Locale.ROOT), parts[2]);
        }

        public String host() {
            return tenant + "." + shard + ".myworkdayjobs.com";
        }

        /** The canonical stored form, {@code tenant/wdN/site}. */
        public String token() {
            return tenant + "/" + shard + "/" + site;
        }

        @Override
        public String toString() {
            return token();
        }
    }

    /**
     * Avature's board token, {@code host/portal}, e.g.
     * {@code usijobs.deloitte.com/careersusi}.
     *
     * Unlike every other host-building token, the host here is a WHOLE hostname
     * on the customer's own domain, not a label under a fixed suffix — Avature
     * portals live wherever the customer points DNS. So shape validation alone
     * cannot make the request safe. This record only guarantees the token is a
     * plain hostname (no port, userinfo, path or IP literal) and a plain portal
     * segment; the fetcher must still send every request through
     * {@code SafeUrlFetcher}, whose address guard refuses private and loopback
     * targets at connect time and on every redirect hop.
     *
     * Both parts are lower-cased: hostnames are case-insensitive, and Avature
     * answers {@code /careersusi} and {@code /careersUSI} identically (verified
     * 2026-11-14), so one board has one stored token.
     */
    public record AvatureToken(String host, String portal) {

        /** @throws AtsFetchException unless the token is exactly {@code hostname/portal} */
        public static AvatureToken parse(String token) {
            if (token == null) {
                throw new AtsFetchException("Avature board token is missing");
            }
            String[] parts = token.split("/", -1);
            if (parts.length != 2
                    || parts[0].length() > 253
                    || !HOSTNAME.matcher(parts[0]).matches()
                    || !AVATURE_PORTAL_PATTERN.matcher(parts[1]).matches()) {
                throw new AtsFetchException(
                        "Avature board token '" + token + "' is not in the form host/portal");
            }
            return new AvatureToken(parts[0].toLowerCase(Locale.ROOT), parts[1].toLowerCase(Locale.ROOT));
        }

        /** The canonical stored form, {@code host/portal}. */
        public String token() {
            return host + "/" + portal;
        }

        @Override
        public String toString() {
            return token();
        }
    }
}
