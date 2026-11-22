package com.jobx.scorer;

import com.jobx.enums.WorkplaceType;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns a posting's display location into normalized facts (audit P0):
 * ISO-2 countries, canonical city names and a {@link WorkplaceType}.
 *
 * It reads the display string every fetcher already produces, so all sixteen
 * sources get location matching without per-fetcher work. Fetchers whose API
 * states the work mode outright (Lever, Ashby) pass it in as a hint, and the
 * hint wins.
 *
 * Shapes seen in real fixtures, all handled:
 *   "Bengaluru" · "Bangalore, Karnataka, India" · "IN, KA, Bengaluru"
 *   "Remote (India)" · "USA / Remote" · "Netherlands - Amsterdam"
 *   "Mumbai (ex Bombay), Gandhinagar, Pune, Bangalore" · "Vilnius" · "Dubai"
 *
 * Deliberately conservative. Anything it cannot place stays empty/UNKNOWN,
 * which the scorer reports as "location unknown". It never guesses India.
 * Two-letter codes are trusted only where they can't be a US state: "IN" as
 * the FIRST segment ("IN, KA, Bengaluru") is India, while "Indianapolis, IN"
 * is not. "US" and "UK" are trusted anywhere, but only in upper case, because
 * lower-case "us" is "join us".
 */
public final class LocationNormalizer {

    public record Normalized(List<String> countryCodes, List<String> cities, WorkplaceType workplaceType) {
        public static final Normalized UNKNOWN = new Normalized(List.of(), List.of(), WorkplaceType.UNKNOWN);

        public boolean hasCountry() {
            return !countryCodes.isEmpty();
        }
    }

    private record Place(String canonical, String country) {}

    private static final Pattern REMOTE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(remote|work from home|wfh|virtual|anywhere|distributed|telecommute)(?![\\p{L}\\p{N}])");
    private static final Pattern HYBRID = Pattern.compile("(?<![\\p{L}\\p{N}])hybrid(?![\\p{L}\\p{N}])");
    private static final Pattern ONSITE = Pattern.compile(
            "(?<![\\p{L}\\p{N}])(on-site|onsite|on site|in office|in-office|office based|office-based)(?![\\p{L}\\p{N}])");
    private static final Pattern SEGMENT_SPLIT = Pattern.compile("[,;/|()·•\\n]|\\s[-–—]\\s");

    /** City spelling → canonical city + country. Ordered longest spelling first so "navi mumbai" wins over "mumbai". */
    private static final Map<String, Place> CITIES = new LinkedHashMap<>();
    private static final Map<String, Pattern> CITY_PATTERNS = new LinkedHashMap<>();
    /** Country/region spelling (lower case) → ISO-2. */
    private static final Map<String, String> COUNTRY_NAMES = new LinkedHashMap<>();
    private static final Map<String, Pattern> COUNTRY_PATTERNS = new LinkedHashMap<>();
    /** Upper-case codes trusted in any segment. */
    private static final Map<String, String> SAFE_CODES = Map.of(
            "USA", "US", "US", "US", "UK", "GB", "GBR", "GB", "IND", "IN", "UAE", "AE", "SGP", "SG");
    private static final Set<String> ISO2 = Set.of(Locale.getISOCountries());

    static {
        Map<String, Place> cities = new HashMap<>();
        // India — canonical names match KeywordAliases' city groups.
        indian(cities, "bengaluru", "bangalore", "bengaluru urban");
        indian(cities, "mumbai", "bombay");
        indian(cities, "navi mumbai");
        indian(cities, "thane");
        indian(cities, "delhi", "new delhi", "delhi ncr", "ncr");
        indian(cities, "gurugram", "gurgaon");
        indian(cities, "noida", "greater noida");
        indian(cities, "ghaziabad");
        indian(cities, "faridabad");
        indian(cities, "hyderabad", "secunderabad");
        indian(cities, "chennai", "madras");
        indian(cities, "kolkata", "calcutta");
        indian(cities, "pune", "poona");
        indian(cities, "ahmedabad");
        indian(cities, "gandhinagar");
        indian(cities, "jaipur");
        indian(cities, "lucknow");
        indian(cities, "chandigarh");
        indian(cities, "mohali");
        indian(cities, "indore");
        indian(cities, "bhopal");
        indian(cities, "kochi", "cochin");
        indian(cities, "thiruvananthapuram", "trivandrum");
        indian(cities, "coimbatore");
        indian(cities, "mysuru", "mysore");
        indian(cities, "mangaluru", "mangalore");
        indian(cities, "vadodara", "baroda");
        indian(cities, "surat");
        indian(cities, "nagpur");
        indian(cities, "bhubaneswar");
        indian(cities, "visakhapatnam", "vizag");
        indian(cities, "vijayawada");
        indian(cities, "ludhiana");
        indian(cities, "amritsar");
        indian(cities, "kanpur");
        indian(cities, "patna");
        indian(cities, "ranchi");
        indian(cities, "guwahati");
        indian(cities, "dehradun");
        indian(cities, "goa");
        // Elsewhere — enough to recognise the big hubs global boards list.
        foreign(cities, "GB", "london", "manchester", "edinburgh", "cambridge");
        foreign(cities, "IE", "dublin");
        foreign(cities, "NL", "amsterdam");
        foreign(cities, "DE", "berlin", "munich", "frankfurt", "hamburg");
        foreign(cities, "FR", "paris");
        foreign(cities, "SG", "singapore");
        foreign(cities, "AE", "dubai", "abu dhabi");
        foreign(cities, "US", "new york", "san francisco", "seattle", "austin", "boston", "chicago",
                "los angeles", "denver", "atlanta", "round rock", "charlotte", "palo alto",
                "mountain view", "sunnyvale", "san jose", "new york city", "nyc");
        foreign(cities, "CA", "toronto", "vancouver", "montreal");
        foreign(cities, "AU", "sydney", "melbourne");
        foreign(cities, "JP", "tokyo");
        foreign(cities, "BR", "sao paulo", "são paulo");
        foreign(cities, "BE", "brussels");
        foreign(cities, "LT", "vilnius");
        foreign(cities, "IL", "tel aviv");
        foreign(cities, "HK", "hong kong");
        foreign(cities, "MY", "kuala lumpur");
        foreign(cities, "PH", "manila");
        foreign(cities, "PL", "warsaw", "krakow");
        foreign(cities, "ES", "madrid", "barcelona");
        foreign(cities, "PT", "lisbon");
        cities.entrySet().stream()
                .sorted((a, b) -> b.getKey().length() - a.getKey().length())
                .forEach(e -> {
                    CITIES.put(e.getKey(), e.getValue());
                    CITY_PATTERNS.put(e.getKey(), TextMatch.compile(e.getKey()));
                });

        country("IN", "india", "bharat", "karnataka", "maharashtra", "telangana", "tamil nadu",
                "haryana", "uttar pradesh", "west bengal", "gujarat", "kerala", "rajasthan",
                "punjab", "andhra pradesh", "odisha", "madhya pradesh");
        country("US", "united states", "united states of america", "u.s.", "u.s.a.",
                "california", "texas", "washington", "massachusetts", "illinois", "colorado",
                "north carolina", "virginia", "new jersey");
        country("GB", "united kingdom", "great britain", "england", "scotland", "wales");
        country("IE", "ireland");
        country("NL", "netherlands", "the netherlands");
        country("DE", "germany");
        country("FR", "france");
        country("SG", "singapore");
        country("AE", "united arab emirates", "uae");
        country("CA", "canada", "ontario", "british columbia");
        country("AU", "australia");
        country("JP", "japan");
        country("BR", "brazil");
        country("BE", "belgium");
        country("LT", "lithuania");
        country("IL", "israel");
        country("PL", "poland");
        country("ES", "spain");
        country("PT", "portugal");
        country("SE", "sweden");
        country("CH", "switzerland");
        country("MX", "mexico");
        country("PH", "philippines");
        country("MY", "malaysia");
        country("ID", "indonesia");
        country("LK", "sri lanka");
        country("BD", "bangladesh");
        country("NP", "nepal");
        country("PK", "pakistan");
        country("CN", "china");
        country("HK", "hong kong");
        country("ZA", "south africa");
        country("NG", "nigeria");
        country("KE", "kenya");
        country("EG", "egypt");
        country("SA", "saudi arabia");
        country("QA", "qatar");
        country("NZ", "new zealand");
        country("IT", "italy");
        country("RO", "romania");
        country("CZ", "czech republic", "czechia");
        country("UA", "ukraine");
        country("VN", "vietnam");
        country("TH", "thailand");
        country("KR", "south korea", "korea");
        country("TW", "taiwan");
        country("AR", "argentina");
        country("CO", "colombia");
        country("CL", "chile");
    }

    private static void indian(Map<String, Place> into, String canonical, String... aliases) {
        into.put(canonical, new Place(canonical, "IN"));
        for (String a : aliases) into.put(a, new Place(canonical, "IN"));
    }

    private static void foreign(Map<String, Place> into, String country, String... names) {
        for (String n : names) into.put(n, new Place(n, country));
    }

    private static void country(String code, String... names) {
        for (String n : names) {
            COUNTRY_NAMES.put(n, code);
            COUNTRY_PATTERNS.put(n, TextMatch.compile(n));
        }
    }

    private LocationNormalizer() {
    }

    /** Normalizes with no work-mode hint from the ATS. */
    public static Normalized normalize(String location) {
        return normalize(location, null);
    }

    /**
     * @param hint the ATS's own work mode when it publishes one, else null.
     *             UNKNOWN is treated as no hint.
     */
    public static Normalized normalize(String location, WorkplaceType hint) {
        if (location == null || location.isBlank()) {
            return hint == null || hint == WorkplaceType.UNKNOWN
                    ? Normalized.UNKNOWN
                    : new Normalized(List.of(), List.of(), hint);
        }
        String lower = TextMatch.lower(location);

        Set<String> cities = new LinkedHashSet<>();
        Set<String> countries = new LinkedHashSet<>();
        // Blank out each city once matched, so "navi mumbai" isn't also read as "mumbai".
        String remaining = lower;
        for (Map.Entry<String, Pattern> e : CITY_PATTERNS.entrySet()) {
            var m = e.getValue().matcher(remaining);
            if (m.find()) {
                Place place = CITIES.get(e.getKey());
                cities.add(place.canonical());
                countries.add(place.country());
                remaining = m.replaceAll(" ");
            }
        }
        for (Map.Entry<String, Pattern> e : COUNTRY_PATTERNS.entrySet()) {
            if (e.getValue().matcher(lower).find()) {
                countries.add(COUNTRY_NAMES.get(e.getKey()));
            }
        }
        String[] segments = SEGMENT_SPLIT.split(location);
        for (int i = 0; i < segments.length; i++) {
            String seg = segments[i].trim();
            if (SAFE_CODES.containsKey(seg)) {
                countries.add(SAFE_CODES.get(seg));
            } else if (i == 0 && segments.length > 1 && seg.length() == 2
                    && seg.equals(seg.toUpperCase(Locale.ROOT)) && ISO2.contains(seg)) {
                countries.add(seg);
            }
        }

        WorkplaceType type;
        if (hint != null && hint != WorkplaceType.UNKNOWN) {
            type = hint;
        } else if (HYBRID.matcher(lower).find()) {
            type = WorkplaceType.HYBRID;
        } else if (REMOTE.matcher(lower).find()) {
            type = WorkplaceType.REMOTE;
        } else if (ONSITE.matcher(lower).find() || !cities.isEmpty()) {
            // A named city with no remote/hybrid marker is an office role.
            // That is how every board in the fixtures writes one.
            type = WorkplaceType.ONSITE;
        } else {
            type = WorkplaceType.UNKNOWN;
        }
        return new Normalized(List.copyOf(countries), List.copyOf(cities), type);
    }

    /**
     * A profile's country entry ("India", "in", "IND") as ISO-2, or null when
     * it can't be recognised. The controller answers null with a 400.
     */
    public static String countryCode(String input) {
        if (input == null || input.isBlank()) return null;
        String t = input.trim();
        String upper = t.toUpperCase(Locale.ROOT);
        if (upper.length() == 2 && ISO2.contains(upper)) return upper;
        if (SAFE_CODES.containsKey(upper)) return SAFE_CODES.get(upper);
        String byName = COUNTRY_NAMES.get(TextMatch.lower(t));
        if (byName != null) return byName;
        // Any country Java knows by its English name.
        for (String code : ISO2) {
            if (new Locale("", code).getDisplayCountry(Locale.ENGLISH).equalsIgnoreCase(t)) {
                return code;
            }
        }
        return null;
    }

    /** A profile's city entry in canonical form: "Bangalore" → "bengaluru". Unknown cities are kept, lower-cased. */
    public static String canonicalCity(String input) {
        if (input == null || input.isBlank()) return null;
        String t = TextMatch.lower(input.trim()).replaceAll("\\s+", " ");
        Place place = CITIES.get(t);
        return place != null ? place.canonical() : t;
    }

    /** "IN" → "India", for explanations. */
    public static String countryName(String code) {
        return new Locale("", code).getDisplayCountry(Locale.ENGLISH);
    }
}
