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
 *   "Bengaluru, KA, IND" · "US-CA-San Francisco" · "Remote (India)"
 *   "USA / Remote" · "Netherlands - Amsterdam" · "Vilnius" · "Dubai"
 *   "Mumbai (ex Bombay), Gandhinagar, Pune, Bangalore"
 *
 * Since 2026-11-22 it also backs the app-wide India-only ingestion filter
 * ({@link IndiaLocationFilter}), which keeps a posting whose location can't be
 * placed. So the vocabulary covers the whole world: every country Java knows,
 * US states and Canadian provinces, the big foreign hubs, every Indian state
 * and union territory, and the Indian cities and tech parks boards list. A
 * foreign place it doesn't know would slip through as "unknown", so a gap
 * here is a leak, and an Indian place mistaken for a foreign one is a lost
 * job. Bump {@link IndiaLocationFilter#CLASSIFIER_VERSION} whenever these
 * lists change, so earlier rejections get a second look.
 *
 * It never guesses India. Codes are trusted only where they can't be read as
 * something else:
 *  - upper-case ISO-3 codes and USA/US/UK/UAE anywhere, as a whole segment;
 *  - an ISO-2 code only as the FIRST part of a multi-part location
 *    ("IN, KA, Bengaluru", "US-CA-San Francisco"), except NA, which boards
 *    write for "not applicable" far more often than for Namibia;
 *  - an ISO-2 code as the LAST of three or more segments, the SuccessFactors
 *    shape "Chennai, TN, IN" / "Bucuresti, B, RO", unless the code is also a
 *    common Indian state abbreviation (TN, HR, MH, GA, ...), which a
 *    three-part Indian address can end on. Rare ones (Sikkim SK, Tripura TR)
 *    are left trusted: Slovakia and Turkey are far likelier;
 *  - a US state or Canadian province code only as the LAST segment, and never
 *    one that is also an Indian state abbreviation (GA is Goa as often as
 *    Georgia, TN is Tamil Nadu, IN is India as often as Indiana).
 * Lower-case "us" is "join us", so codes are matched in upper case only.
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
    /** Splits "US-CA-San Francisco" into its parts, for the code checks only. */
    private static final Pattern TOKEN_SPLIT = Pattern.compile("\\s*[-–—]\\s*");

    /** City spelling → canonical city + country. Ordered longest spelling first so "navi mumbai" wins over "mumbai". */
    private static final Map<String, Place> CITIES = new LinkedHashMap<>();
    private static final Map<String, Pattern> CITY_PATTERNS = new LinkedHashMap<>();
    /** Country, state or province spelling (lower case) → ISO-2. Longest first. */
    private static final Map<String, String> COUNTRY_NAMES = new LinkedHashMap<>();
    private static final Map<String, Pattern> COUNTRY_PATTERNS = new LinkedHashMap<>();
    /** Regions that never include India ("Remote - EMEA"). */
    private static final Map<String, Pattern> FOREIGN_REGIONS = new LinkedHashMap<>();
    /** Upper-case region codes, matched as a whole segment. */
    private static final Set<String> FOREIGN_REGION_CODES = Set.of(
            "EMEA", "EU", "LATAM", "AMER", "AMERICAS", "NORAM", "ANZ", "DACH", "MENA", "GCC", "UKI", "UK&I");
    /** Upper-case codes trusted in any segment. */
    private static final Map<String, String> SAFE_CODES = new HashMap<>(Map.of(
            "USA", "US", "US", "US", "UK", "GB", "UAE", "AE"));
    /** Every ISO-2 code Java knows. */
    private static final Set<String> ISO2 = Set.of(Locale.getISOCountries());
    private static final Map<String, String> ISO3_TO_ISO2 = new HashMap<>();
    /** US state and Canadian province codes trusted as the last segment. */
    private static final Map<String, String> TRAILING_CODES = new HashMap<>();
    /** ISO-2 codes that are also Indian state/UT abbreviations, never trusted as a trailing country. */
    private static final Set<String> INDIAN_STATE_ISO2 = Set.of(
            "TN", "HR", "MH", "GA", "AS", "ML", "MN", "MZ", "PY", "CG", "MP");

    static {
        // ---------------------------------------------------------------- cities
        Map<String, Place> cities = new HashMap<>();
        // India. Canonical names match KeywordAliases' city groups. Tech parks
        // and districts boards write instead of the city map onto the city.
        indian(cities, "bengaluru", "bangalore", "bengaluru urban", "bangalore urban", "whitefield",
                "electronic city", "electronics city", "koramangala", "manyata tech park");
        indian(cities, "mumbai", "bombay", "andheri", "powai", "goregaon", "malad", "vikhroli",
                "bandra kurla complex", "lower parel", "worli");
        indian(cities, "navi mumbai", "airoli", "vashi", "belapur");
        indian(cities, "thane");
        indian(cities, "delhi", "new delhi", "delhi ncr", "ncr", "nct of delhi");
        indian(cities, "gurugram", "gurgaon");
        indian(cities, "manesar");
        indian(cities, "noida", "greater noida");
        indian(cities, "ghaziabad");
        indian(cities, "faridabad");
        indian(cities, "sonipat", "sonepat");
        indian(cities, "panipat");
        indian(cities, "karnal");
        indian(cities, "rohtak");
        indian(cities, "bhiwadi");
        indian(cities, "neemrana");
        indian(cities, "hyderabad", "secunderabad", "hitec city", "hitech city", "gachibowli", "madhapur",
                "kondapur", "nanakramguda");
        indian(cities, "chennai", "madras", "guindy", "siruseri", "perungudi", "tidel park");
        indian(cities, "sriperumbudur");
        indian(cities, "chengalpattu");
        indian(cities, "kolkata", "calcutta", "rajarhat", "new town kolkata");
        indian(cities, "howrah");
        indian(cities, "pune", "poona", "hinjewadi", "hinjawadi", "kharadi", "magarpatta", "viman nagar",
                "baner", "yerwada");
        indian(cities, "pimpri-chinchwad", "pimpri chinchwad");
        indian(cities, "ahmedabad");
        indian(cities, "gandhinagar", "gift city");
        indian(cities, "jaipur");
        indian(cities, "jodhpur");
        indian(cities, "udaipur");
        indian(cities, "kota");
        indian(cities, "ajmer");
        indian(cities, "lucknow");
        indian(cities, "kanpur");
        indian(cities, "agra");
        indian(cities, "varanasi", "benaras", "banaras");
        indian(cities, "prayagraj", "allahabad");
        indian(cities, "meerut");
        indian(cities, "aligarh");
        indian(cities, "bareilly");
        indian(cities, "gorakhpur");
        indian(cities, "chandigarh");
        indian(cities, "mohali", "sas nagar");
        indian(cities, "panchkula");
        indian(cities, "zirakpur");
        indian(cities, "ludhiana");
        indian(cities, "amritsar");
        indian(cities, "jalandhar");
        indian(cities, "indore");
        indian(cities, "bhopal");
        indian(cities, "gwalior");
        indian(cities, "jabalpur");
        indian(cities, "ujjain");
        indian(cities, "raipur");
        indian(cities, "bhilai");
        indian(cities, "kochi", "cochin", "ernakulam", "infopark", "kakkanad");
        indian(cities, "thiruvananthapuram", "trivandrum", "technopark");
        indian(cities, "kozhikode", "calicut");
        indian(cities, "thrissur", "trichur");
        indian(cities, "coimbatore");
        indian(cities, "madurai");
        indian(cities, "tiruchirappalli", "trichy");
        indian(cities, "tiruppur", "tirupur");
        indian(cities, "vellore");
        indian(cities, "hosur");
        indian(cities, "mysuru", "mysore");
        indian(cities, "mangaluru", "mangalore");
        indian(cities, "hubballi", "hubli", "hubli-dharwad");
        indian(cities, "belagavi", "belgaum");
        indian(cities, "davanagere", "davangere");
        indian(cities, "vadodara", "baroda");
        indian(cities, "surat");
        indian(cities, "rajkot");
        indian(cities, "anand");
        indian(cities, "vapi");
        indian(cities, "bharuch");
        indian(cities, "jamnagar");
        indian(cities, "bhavnagar");
        indian(cities, "nagpur");
        indian(cities, "nashik", "nasik");
        indian(cities, "aurangabad", "chhatrapati sambhajinagar");
        indian(cities, "kolhapur");
        indian(cities, "solapur");
        indian(cities, "bhubaneswar", "bhubaneshwar");
        indian(cities, "cuttack");
        indian(cities, "visakhapatnam", "vizag", "vishakhapatnam");
        indian(cities, "vijayawada");
        indian(cities, "guntur");
        indian(cities, "tirupati");
        indian(cities, "nellore");
        indian(cities, "kakinada");
        indian(cities, "rajahmundry", "rajamahendravaram");
        indian(cities, "warangal");
        indian(cities, "patna");
        indian(cities, "ranchi");
        indian(cities, "jamshedpur");
        indian(cities, "dhanbad");
        indian(cities, "guwahati");
        indian(cities, "shillong");
        indian(cities, "imphal");
        indian(cities, "agartala");
        indian(cities, "aizawl");
        indian(cities, "gangtok");
        indian(cities, "itanagar");
        indian(cities, "kohima");
        indian(cities, "dehradun");
        indian(cities, "haridwar");
        indian(cities, "rishikesh");
        indian(cities, "shimla");
        indian(cities, "dharamshala", "dharamsala");
        indian(cities, "srinagar");
        indian(cities, "jammu");
        indian(cities, "leh");
        indian(cities, "goa", "panaji", "panjim", "margao", "madgaon");
        indian(cities, "puducherry", "pondicherry");
        indian(cities, "siliguri");
        indian(cities, "durgapur");
        indian(cities, "asansol");
        indian(cities, "port blair");
        indian(cities, "silvassa");

        // Elsewhere. Only names that can't be read as an Indian place or an
        // everyday word ("Reading", "Nice", "Salem" and "Durham" are left out).
        foreign(cities, "US", "new york", "new york city", "nyc", "brooklyn", "manhattan", "san francisco",
                "south san francisco", "bay area", "sf bay area", "oakland", "berkeley", "san jose", "santa clara",
                "sunnyvale", "mountain view", "palo alto", "menlo park", "cupertino", "redwood city", "san mateo",
                "fremont", "los angeles", "santa monica", "irvine", "san diego", "seattle", "bellevue", "redmond",
                "kirkland", "portland", "austin", "dallas", "houston", "san antonio", "plano", "irving",
                "chicago", "boston", "somerville", "denver", "boulder", "atlanta", "miami", "orlando", "tampa",
                "raleigh", "charlotte", "nashville", "phoenix", "scottsdale", "salt lake city", "las vegas",
                "minneapolis", "detroit", "pittsburgh", "philadelphia", "washington dc", "washington d.c.",
                "baltimore", "columbus", "cincinnati", "cleveland", "indianapolis", "st. louis", "st louis",
                "kansas city", "round rock", "herndon", "reston", "mclean", "arlington", "jersey city",
                "hoboken", "newark", "stamford", "hartford", "providence", "madison", "milwaukee", "omaha",
                "sacramento", "honolulu", "new orleans", "lehi", "draper");
        foreign(cities, "CA", "toronto", "vancouver", "montreal", "montréal", "ottawa", "calgary", "edmonton",
                "waterloo", "kitchener", "mississauga", "winnipeg", "quebec city", "halifax");
        foreign(cities, "GB", "london", "manchester", "edinburgh", "glasgow", "birmingham", "bristol", "leeds",
                "belfast", "oxford", "cambridge", "cardiff", "sheffield", "liverpool", "nottingham",
                "newcastle upon tyne", "brighton", "milton keynes");
        foreign(cities, "IE", "dublin", "cork", "galway", "limerick");
        foreign(cities, "NL", "amsterdam", "rotterdam", "utrecht", "eindhoven", "the hague");
        foreign(cities, "DE", "berlin", "munich", "münchen", "frankfurt", "hamburg", "cologne", "köln",
                "stuttgart", "düsseldorf", "dusseldorf", "leipzig", "karlsruhe");
        foreign(cities, "FR", "paris", "lyon", "toulouse", "marseille", "lille");
        foreign(cities, "ES", "madrid", "barcelona", "valencia", "malaga", "málaga");
        foreign(cities, "PT", "lisbon", "lisboa", "porto");
        foreign(cities, "IT", "milan", "milano", "rome", "roma", "turin");
        foreign(cities, "CH", "zurich", "zürich", "geneva", "basel", "lausanne", "bern");
        foreign(cities, "AT", "vienna", "wien");
        foreign(cities, "BE", "brussels", "antwerp");
        foreign(cities, "DK", "copenhagen");
        foreign(cities, "SE", "stockholm", "gothenburg", "malmö", "malmo");
        foreign(cities, "NO", "oslo");
        foreign(cities, "FI", "helsinki");
        foreign(cities, "PL", "warsaw", "krakow", "kraków", "wroclaw", "wrocław", "gdansk", "gdańsk", "poznan",
                "poznań", "lodz", "łódź");
        foreign(cities, "CZ", "prague", "brno");
        foreign(cities, "HU", "budapest");
        foreign(cities, "RO", "bucharest", "bucuresti", "bucurești", "cluj-napoca", "cluj", "iasi", "iași");
        foreign(cities, "BG", "sofia");
        foreign(cities, "GR", "athens");
        foreign(cities, "RS", "belgrade");
        foreign(cities, "HR", "zagreb");
        foreign(cities, "EE", "tallinn");
        foreign(cities, "LV", "riga");
        foreign(cities, "LT", "vilnius", "kaunas");
        foreign(cities, "UA", "kyiv", "kiev", "lviv", "kharkiv");
        foreign(cities, "TR", "istanbul", "ankara");
        foreign(cities, "AE", "dubai", "abu dhabi", "sharjah");
        foreign(cities, "SA", "riyadh", "jeddah", "dammam", "khobar", "al khobar");
        foreign(cities, "QA", "doha");
        foreign(cities, "BH", "manama");
        foreign(cities, "OM", "muscat");
        foreign(cities, "KW", "kuwait city");
        foreign(cities, "IL", "tel aviv", "jerusalem", "haifa", "herzliya");
        foreign(cities, "EG", "cairo");
        foreign(cities, "JO", "amman");
        foreign(cities, "SG", "singapore");
        foreign(cities, "HK", "hong kong");
        foreign(cities, "JP", "tokyo", "osaka", "kyoto", "yokohama");
        foreign(cities, "KR", "seoul");
        foreign(cities, "CN", "beijing", "shanghai", "shenzhen", "guangzhou", "hangzhou", "chengdu", "suzhou");
        foreign(cities, "TW", "taipei");
        foreign(cities, "MY", "kuala lumpur", "penang", "kota kinabalu", "cyberjaya", "petaling jaya");
        foreign(cities, "ID", "jakarta");
        foreign(cities, "TH", "bangkok");
        foreign(cities, "PH", "manila", "makati", "taguig", "cebu", "pasig", "quezon city");
        foreign(cities, "VN", "ho chi minh city", "hanoi");
        foreign(cities, "LK", "colombo");
        foreign(cities, "BD", "dhaka");
        foreign(cities, "PK", "karachi", "lahore", "islamabad");
        foreign(cities, "NP", "kathmandu");
        foreign(cities, "AU", "sydney", "melbourne", "brisbane", "perth", "adelaide", "canberra");
        foreign(cities, "NZ", "auckland", "wellington");
        foreign(cities, "BR", "sao paulo", "são paulo", "rio de janeiro", "belo horizonte", "curitiba");
        foreign(cities, "MX", "mexico city", "guadalajara", "monterrey");
        foreign(cities, "CO", "bogota", "bogotá", "medellin", "medellín");
        foreign(cities, "AR", "buenos aires");
        foreign(cities, "CL", "santiago");
        foreign(cities, "PE", "lima");
        foreign(cities, "UY", "montevideo");
        foreign(cities, "CR", "san josé");
        foreign(cities, "ZA", "johannesburg", "cape town", "pretoria", "durban");
        foreign(cities, "NG", "lagos");
        foreign(cities, "KE", "nairobi");
        foreign(cities, "MA", "casablanca");
        foreign(cities, "RW", "kigali");
        foreign(cities, "GH", "accra");
        // Second-tier cities, found by the dry run over real stored postings
        // (IndiaFilterDryRun): each one here leaked through as "unknown".
        foreign(cities, "US", "springfield", "itasca", "plymouth", "lincolnton", "farmington hills", "little rock",
                "tucson", "albuquerque", "el paso", "fort worth", "oklahoma city", "tulsa", "memphis", "louisville",
                "richmond", "virginia beach", "jacksonville", "fort lauderdale", "boca raton", "st. petersburg",
                "huntsville", "knoxville", "chattanooga", "greenville", "charleston", "savannah", "des moines",
                "grand rapids", "ann arbor", "dearborn", "akron", "dayton", "albany", "white plains", "princeton",
                "wilmington", "new haven", "waltham", "framingham", "burlington", "santa barbara", "pasadena",
                "burbank", "glendale", "long beach", "anaheim", "costa mesa", "carlsbad", "riverside", "fresno",
                "bakersfield", "reno", "boise", "spokane", "tacoma", "anchorage", "chandler", "tempe", "frisco",
                "richardson", "the woodlands", "sugar land", "katy", "cedar rapids", "overland park", "st. paul",
                "saint paul", "eden prairie", "naperville", "schaumburg", "evanston", "oak brook", "deerfield",
                "northbrook", "alpharetta", "cary", "research triangle park", "morrisville", "chapel hill",
                "milpitas", "los gatos", "san ramon", "pleasanton", "walnut creek", "emeryville", "foster city",
                "burlingame", "south jordan", "provo", "broomfield", "fort collins", "colorado springs",
                "conshohocken", "king of prussia", "malvern", "rochester", "buffalo grove", "long island");
        foreign(cities, "CA", "saskatoon", "markham", "burnaby", "brampton", "oakville", "richmond hill", "laval",
                "gatineau", "sherbrooke", "london, on", "hamilton", "kingston", "st. john's", "victoria, bc");
        foreign(cities, "GB", "aberdeen", "dundee", "swansea", "southampton", "coventry", "leicester", "york",
                "chester", "slough", "guildford", "basingstoke", "bracknell", "farnborough", "warwick",
                "cheltenham", "gloucester", "norwich", "ipswich", "exeter", "derby", "stoke-on-trent",
                "wolverhampton", "croydon", "watford", "uxbridge", "hemel hempstead", "stevenage", "crawley",
                "chelmsford", "colchester", "newcastle", "surrey", "sunderland", "portsmouth", "bournemouth");
        foreign(cities, "IE", "waterford", "kilkenny", "sligo", "athlone");
        foreign(cities, "FR", "neuilly-sur-seine", "blagnac", "nantes", "bordeaux", "strasbourg", "montpellier",
                "rennes", "grenoble", "sophia antipolis", "la défense", "la defense", "issy-les-moulineaux",
                "boulogne-billancourt", "courbevoie", "puteaux", "nanterre", "levallois-perret", "saint-denis",
                "valbonne", "massy", "rouen", "le mans", "brest", "dijon", "clermont-ferrand", "nancy", "metz");
        foreign(cities, "IT", "bologna", "treviso", "florence", "firenze", "naples", "napoli", "palermo", "padua",
                "padova", "pescara", "genoa", "genova", "venice", "venezia", "verona", "bari", "catania", "assago",
                "rubano", "trieste", "bergamo", "brescia", "modena", "parma", "pisa", "ivrea", "segrate", "vimercate",
                "cagliari", "torino", "milano");
        foreign(cities, "ES", "bilbao", "seville", "sevilla", "zaragoza", "palma de mallorca", "valladolid",
                "alicante", "murcia", "granada", "san sebastián", "san sebastian", "las palmas", "santander",
                "oviedo", "gijón", "gijon", "vigo", "a coruña", "a coruna", "pamplona", "tarragona", "girona");
        foreign(cities, "PT", "aveiro", "braga", "coimbra", "faro", "funchal");
        foreign(cities, "DE", "kronberg", "magdeburg", "dresden", "hannover", "hanover", "nuremberg", "nürnberg",
                "bremen", "essen", "dortmund", "bonn", "mannheim", "heidelberg", "wiesbaden", "mainz", "ulm",
                "augsburg", "freiburg", "darmstadt", "walldorf", "wolfsburg", "ingolstadt", "erlangen", "jena",
                "potsdam", "reutlingen", "aachen", "kiel", "münster", "munster", "regensburg", "bochum",
                "wuppertal", "duisburg", "gelsenkirchen", "leinfelden-echterdingen", "wernau", "böblingen",
                "boblingen", "sindelfingen", "ludwigsburg", "eschborn", "neckarsulm", "gerlingen");
        foreign(cities, "AT", "salzburg", "innsbruck", "graz", "linz", "klagenfurt");
        foreign(cities, "CH", "sierre", "lucerne", "luzern", "lugano", "zug", "winterthur", "genève", "geneve",
                "st. gallen", "baden");
        foreign(cities, "BE", "ghent", "gent", "leuven", "liège", "liege", "mechelen", "diegem", "zaventem",
                "charleroi", "namur", "hasselt");
        foreign(cities, "NL", "den haag", "groningen", "leiden", "delft", "haarlem", "amstelveen", "hoofddorp",
                "schiphol", "nijmegen", "arnhem", "maastricht", "breda", "tilburg", "almere", "zwolle", "enschede");
        foreign(cities, "LU", "belvaux", "esch-sur-alzette", "kirchberg", "bertrange");
        foreign(cities, "SK", "bratislava", "kosice", "košice", "zilina", "žilina");
        foreign(cities, "SI", "ljubljana", "maribor");
        foreign(cities, "BA", "sarajevo");
        foreign(cities, "MK", "skopje");
        foreign(cities, "AL", "tirana");
        foreign(cities, "MT", "qormi", "valletta", "sliema", "birkirkara", "st julian's", "st. julian's");
        foreign(cities, "CY", "nicosia", "limassol", "larnaca");
        foreign(cities, "IS", "reykjavik", "reykjavík");
        foreign(cities, "EE", "tartu");
        foreign(cities, "BY", "minsk");
        foreign(cities, "MD", "chisinau", "chișinău");
        foreign(cities, "GE", "tbilisi");
        foreign(cities, "AM", "yerevan");
        foreign(cities, "AZ", "baku");
        foreign(cities, "DK", "aarhus", "odense", "aalborg", "lyngby", "ballerup");
        foreign(cities, "NO", "bergen", "trondheim", "stavanger");
        foreign(cities, "FI", "espoo", "tampere", "oulu", "turku", "vantaa");
        foreign(cities, "SE", "uppsala", "lund", "linköping", "linkoping", "västerås", "vasteras", "kista");
        foreign(cities, "PL", "warszawa", "katowice", "szczecin", "lublin", "bydgoszcz", "gdynia", "rzeszów",
                "rzeszow", "bielsko-biała", "bielsko-biala", "gliwice", "opole");
        foreign(cities, "CZ", "ostrava", "plzen", "plzeň", "olomouc");
        foreign(cities, "HU", "debrecen", "szeged", "győr", "gyor", "miskolc", "hatvan", "pécs", "pecs",
                "székesfehérvár", "kecskemét", "kecskemet");
        foreign(cities, "RO", "timisoara", "timișoara", "timişoara", "brasov", "brașov", "sibiu", "craiova",
                "constanta", "constanța", "oradea", "targu mures");
        foreign(cities, "BG", "plovdiv", "varna", "burgas");
        foreign(cities, "GR", "thessaloniki", "patras");
        foreign(cities, "RS", "novi sad", "niš");
        foreign(cities, "UA", "odesa", "odessa", "dnipro", "zaporizhzhia", "vinnytsia");
        foreign(cities, "TR", "izmir", "i̇zmir", "bursa", "antalya", "gebze", "kocaeli", "eskisehir", "eskişehir");
        foreign(cities, "TN", "tunis", "sfax", "sousse");
        foreign(cities, "DZ", "algiers");
        foreign(cities, "MA", "rabat", "tangier", "tanger", "marrakech", "marrakesh", "fes", "fez");
        foreign(cities, "ZA", "midrand", "sandton", "centurion", "stellenbosch", "port elizabeth", "gqeberha",
                "bloemfontein", "east london");
        foreign(cities, "NG", "abuja", "ibadan", "port harcourt");
        foreign(cities, "KE", "mombasa", "kisumu");
        foreign(cities, "UG", "kampala");
        foreign(cities, "TZ", "dar es salaam", "dodoma");
        foreign(cities, "ET", "addis ababa");
        foreign(cities, "ZM", "lusaka");
        foreign(cities, "ZW", "harare");
        foreign(cities, "BW", "gaborone");
        foreign(cities, "NA", "windhoek");
        foreign(cities, "MZ", "maputo");
        foreign(cities, "AO", "luanda");
        foreign(cities, "CD", "kinshasa");
        foreign(cities, "SN", "dakar");
        foreign(cities, "CI", "abidjan");
        foreign(cities, "CM", "douala", "yaoundé", "yaounde");
        foreign(cities, "MU", "port louis", "ebene");
        foreign(cities, "LB", "beirut");
        foreign(cities, "IQ", "baghdad", "erbil");
        foreign(cities, "IR", "tehran");
        foreign(cities, "AE", "al ain", "ras al khaimah", "ajman", "fujairah");
        foreign(cities, "SA", "mecca", "makkah", "medina", "madinah", "neom", "tabuk", "dhahran");
        foreign(cities, "UZ", "tashkent", "samarkand");
        foreign(cities, "KZ", "almaty", "astana", "nur-sultan");
        foreign(cities, "KG", "bishkek");
        foreign(cities, "MN", "ulaanbaatar", "ulan bator");
        foreign(cities, "TW", "tainan", "taichung", "kaohsiung", "hsinchu", "taoyuan", "new taipei");
        foreign(cities, "KR", "busan", "incheon", "pangyo", "seongnam", "suwon", "daejeon", "daegu");
        foreign(cities, "JP", "fukuoka", "nagoya", "sapporo", "kobe", "sendai", "kawasaki", "hiroshima");
        foreign(cities, "CN", "wuxi", "nanjing", "wuhan", "xi'an", "xian", "tianjin", "dalian", "qingdao",
                "xiamen", "chongqing", "hefei", "ningbo", "changsha", "zhuhai", "dongguan", "foshan", "shenyang",
                "harbin", "jinan", "zhengzhou", "kunming", "changchun", "fuzhou", "nanning");
        foreign(cities, "VN", "ho chi minh", "ho chiminh", "hcmc", "saigon", "da nang", "danang", "haiphong",
                "hai phong", "can tho");
        foreign(cities, "KH", "phnom penh");
        foreign(cities, "LA", "vientiane");
        foreign(cities, "MM", "yangon", "rangoon", "mandalay");
        foreign(cities, "ID", "bandung", "surabaya", "bekasi", "tangerang", "batam", "yogyakarta", "medan",
                "semarang", "denpasar", "bali", "depok", "bogor");
        foreign(cities, "MY", "johor bahru", "putrajaya", "shah alam", "ipoh", "melaka", "malacca", "subang jaya",
                "bayan lepas");
        foreign(cities, "TH", "chiang mai", "phuket", "pattaya", "nonthaburi");
        foreign(cities, "PH", "davao", "iloilo", "bacolod", "clark", "alabang", "mandaluyong", "ortigas", "pasay",
                "parañaque", "paranaque", "muntinlupa", "bonifacio global city");
        foreign(cities, "PK", "rawalpindi", "faisalabad", "multan", "peshawar", "quetta");
        foreign(cities, "BD", "chittagong", "chattogram", "sylhet", "khulna");
        foreign(cities, "LK", "kandy", "galle", "jaffna");
        foreign(cities, "NP", "pokhara", "lalitpur", "bhaktapur");
        foreign(cities, "BT", "thimphu");
        foreign(cities, "AU", "gold coast", "hobart", "darwin", "geelong", "wollongong", "parramatta",
                "north sydney", "macquarie park", "newcastle, nsw");
        foreign(cities, "NZ", "christchurch", "dunedin");
        foreign(cities, "BR", "barueri", "campinas", "piracicaba", "florianopolis", "florianópolis", "porto alegre",
                "recife", "fortaleza", "brasilia", "brasília", "sorocaba", "joinville", "blumenau", "manaus",
                "goiania", "goiânia", "uberlandia", "uberlândia", "ribeirao preto", "ribeirão preto",
                "sao jose dos campos", "são josé dos campos", "jundiai", "jundiaí", "hortolandia", "hortolândia",
                "belém", "londrina", "maringá", "maringa", "santo andré", "santo andre", "são bernardo do campo",
                "sao bernardo do campo", "osasco", "guarulhos", "niteroi", "niterói");
        foreign(cities, "MX", "puebla", "queretaro", "querétaro", "tijuana", "cancun", "cancún", "mérida", "merida",
                "aguascalientes", "chihuahua", "ciudad juarez", "ciudad juárez", "saltillo", "toluca", "zapopan",
                "hermosillo", "san luis potosí", "san luis potosi", "morelia", "leon, gto", "león");
        foreign(cities, "CO", "cali", "barranquilla", "cartagena", "bucaramanga", "pereira");
        foreign(cities, "AR", "caba", "córdoba", "cordoba", "rosario", "mendoza", "la plata", "tucumán");
        foreign(cities, "PY", "asuncion", "asunción");
        foreign(cities, "BO", "la paz", "cochabamba");
        foreign(cities, "CL", "valparaiso", "valparaíso", "concepcion", "concepción", "viña del mar");
        foreign(cities, "PE", "arequipa", "trujillo");
        foreign(cities, "EC", "quito", "guayaquil", "cuenca");
        foreign(cities, "VE", "caracas", "maracaibo");
        foreign(cities, "PA", "panama city");
        foreign(cities, "NI", "managua");
        foreign(cities, "SV", "san salvador");
        foreign(cities, "GT", "guatemala city");
        foreign(cities, "HN", "tegucigalpa", "san pedro sula");
        foreign(cities, "CR", "heredia", "belen", "belén", "alajuela", "cartago", "escazú", "escazu");
        foreign(cities, "DO", "santo domingo", "santiago de los caballeros");
        foreign(cities, "CU", "havana");
        foreign(cities, "JM", "montego bay");
        foreign(cities, "TT", "port of spain");
        foreign(cities, "BS", "nassau");
        foreign(cities, "KY", "camana bay", "grand cayman");
        foreign(cities, "BM", "pembroke");
        foreign(cities, "PR", "san juan");
        cities.entrySet().stream()
                .sorted((a, b) -> b.getKey().length() - a.getKey().length())
                .forEach(e -> {
                    CITIES.put(e.getKey(), e.getValue());
                    CITY_PATTERNS.put(e.getKey(), TextMatch.compile(e.getKey()));
                });

        // ------------------------------------------- countries, states, provinces
        Map<String, String> names = new HashMap<>();
        // Every country Java knows, by its English name. Parenthesized and
        // dashed qualifiers are dropped ("Myanmar (Burma)" → "myanmar",
        // "Congo - Kinshasa" → "congo").
        for (String code : ISO2) {
            String display = new Locale("", code).getDisplayCountry(Locale.ENGLISH);
            String base = TextMatch.lower(display.replaceAll("\\s*\\(.*\\)", "").replaceAll("\\s+-\\s+.*", ""))
                    .replace(" sar china", "").trim();
            if (!base.isEmpty() && !base.equals(code.toLowerCase(Locale.ROOT))) {
                names.put(base, code);
            }
        }
        name(names, "IN", "india", "bharat",
                // States
                "andhra pradesh", "arunachal pradesh", "assam", "bihar", "chhattisgarh", "gujarat", "haryana",
                "himachal pradesh", "jharkhand", "karnataka", "kerala", "madhya pradesh", "maharashtra",
                "manipur", "meghalaya", "mizoram", "nagaland", "odisha", "orissa", "punjab", "rajasthan",
                "sikkim", "tamil nadu", "tamilnadu", "telangana", "tripura", "uttar pradesh", "uttarakhand",
                "uttaranchal", "west bengal",
                // Union territories
                "andaman and nicobar", "andaman & nicobar", "dadra and nagar haveli", "daman and diu",
                "jammu and kashmir", "jammu & kashmir", "ladakh", "lakshadweep");
        name(names, "US", "united states", "united states of america", "u.s.", "u.s.a.", "alabama", "alaska",
                "arizona", "arkansas", "california", "colorado", "connecticut", "delaware", "florida", "hawaii",
                "idaho", "illinois", "indiana", "iowa", "kansas", "kentucky", "louisiana", "maine", "maryland",
                "massachusetts", "michigan", "minnesota", "mississippi", "missouri", "montana", "nebraska",
                "nevada", "new hampshire", "new jersey", "new mexico", "north carolina", "north dakota", "ohio",
                "oklahoma", "oregon", "pennsylvania", "rhode island", "south carolina", "south dakota",
                "tennessee", "texas", "utah", "vermont", "virginia", "washington", "west virginia", "wisconsin",
                "wyoming", "district of columbia");
        name(names, "GB", "united kingdom", "great britain", "britain", "england", "scotland", "wales",
                "northern ireland");
        name(names, "CA", "ontario", "quebec", "québec", "british columbia", "alberta", "manitoba",
                "saskatchewan", "nova scotia", "new brunswick", "newfoundland");
        name(names, "AU", "new south wales", "queensland", "victoria", "western australia", "tasmania");
        name(names, "NL", "the netherlands", "holland");
        name(names, "AE", "uae", "emirates");
        name(names, "CZ", "czech republic");
        name(names, "KR", "korea", "south korea");
        name(names, "TR", "turkey", "türkiye");
        name(names, "HK", "hong kong");
        name(names, "MO", "macau", "macao");
        name(names, "MM", "burma");
        name(names, "CI", "ivory coast");
        name(names, "VN", "vietnam");
        name(names, "RU", "russia");
        names.entrySet().stream()
                .sorted((a, b) -> b.getKey().length() - a.getKey().length())
                .forEach(e -> {
                    COUNTRY_NAMES.put(e.getKey(), e.getValue());
                    COUNTRY_PATTERNS.put(e.getKey(), TextMatch.compile(e.getKey()));
                });

        // ------------------------------------------------------------- regions
        for (String region : List.of("emea", "europe", "european union", "latam", "latin america",
                "south america", "north america", "central america", "americas", "nordics", "nordic",
                "benelux", "middle east", "africa", "oceania", "australasia", "southeast asia",
                "south east asia", "south-east asia", "eastern europe", "western europe", "central europe")) {
            FOREIGN_REGIONS.put(region, TextMatch.compile(region));
        }

        // --------------------------------------------------------------- codes
        for (String code : ISO2) {
            String iso3 = new Locale("", code).getISO3Country();
            if (!iso3.isEmpty()) ISO3_TO_ISO2.putIfAbsent(iso3, code);
            // AND/ARE/PER/CAN read as words in an upper-case title; leave them out.
            if (!iso3.isEmpty() && !Set.of("AND", "ARE", "PER", "CAN").contains(iso3)) {
                SAFE_CODES.putIfAbsent(iso3, code);
            }
        }
        // US states and Canadian provinces, minus every code that is also an
        // Indian state abbreviation (AR AS CT GA MN OR TN UT) or India (IN).
        for (String code : List.of("AL", "AK", "AZ", "CA", "CO", "DE", "FL", "HI", "ID", "IL", "IA", "KS",
                "KY", "LA", "ME", "MD", "MA", "MI", "MS", "MO", "MT", "NE", "NV", "NH", "NJ", "NM", "NY", "NC",
                "ND", "OH", "OK", "PA", "RI", "SC", "SD", "TX", "VT", "VA", "WA", "WV", "WI", "WY", "DC")) {
            TRAILING_CODES.put(code, "US");
        }
        for (String code : List.of("ON", "BC", "QC", "AB", "MB", "NS")) {
            TRAILING_CODES.put(code, "CA");
        }
    }

    private static void indian(Map<String, Place> into, String canonical, String... aliases) {
        into.put(canonical, new Place(canonical, "IN"));
        for (String a : aliases) into.put(a, new Place(canonical, "IN"));
    }

    private static void foreign(Map<String, Place> into, String country, String... names) {
        for (String n : names) into.put(n, new Place(n, country));
    }

    private static void name(Map<String, String> into, String code, String... names) {
        for (String n : names) into.put(n, code);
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
        return normalize(location, hint, CountryHints.NONE);
    }

    /**
     * @param countries the ATS's structured country fields (PR B). Complete
     *                  hints replace the countries read from the string;
     *                  partial ones are added to them. See {@link CountryHints}.
     */
    public static Normalized normalize(String location, WorkplaceType hint, CountryHints countries) {
        Normalized parsed = parse(location, hint);
        if (countries == null || countries.isEmpty()) return parsed;
        List<String> codes;
        if (countries.complete()) {
            codes = countries.codes();
        } else {
            Set<String> union = new LinkedHashSet<>(parsed.countryCodes());
            union.addAll(countries.codes());
            codes = List.copyOf(union);
        }
        return new Normalized(codes, parsed.cities(), parsed.workplaceType());
    }

    private static Normalized parse(String location, WorkplaceType hint) {
        if (location == null || location.isBlank()) {
            return hint == null || hint == WorkplaceType.UNKNOWN
                    ? Normalized.UNKNOWN
                    : new Normalized(List.of(), List.of(), hint);
        }
        String lower = TextMatch.lower(location);

        Set<String> cities = new LinkedHashSet<>();
        Set<String> countries = new LinkedHashSet<>();
        // Blank out each place once matched, so "navi mumbai" isn't also read
        // as "mumbai", or "new mexico" as "mexico".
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
            var m = e.getValue().matcher(remaining);
            if (m.find()) {
                countries.add(COUNTRY_NAMES.get(e.getKey()));
                remaining = m.replaceAll(" ");
            }
        }
        countries.addAll(codes(location));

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

    /** Countries named by upper-case codes, under the trust rules in the class comment. */
    private static Set<String> codes(String location) {
        Set<String> out = new LinkedHashSet<>();
        String[] segments = SEGMENT_SPLIT.split(location);
        int last = segments.length - 1;
        while (last >= 0 && segments[last].isBlank()) last--;
        for (int i = 0; i <= last; i++) {
            String seg = segments[i].trim();
            if (seg.isEmpty()) continue;
            String[] tokens = TOKEN_SPLIT.split(seg);
            for (int t = 0; t < tokens.length; t++) {
                String token = tokens[t].trim();
                if (SAFE_CODES.containsKey(token)) {
                    out.add(SAFE_CODES.get(token));
                } else if (i == 0 && t == 0 && (segments.length > 1 || tokens.length > 1)
                        && token.length() == 2 && token.equals(token.toUpperCase(Locale.ROOT))
                        && ISO2.contains(token) && !token.equals("NA")) {
                    out.add(token);
                } else if (i == last && last >= 2 && tokens.length == 1 && token.length() == 2
                        && ISO2.contains(token) && !INDIAN_STATE_ISO2.contains(token)) {
                    out.add(token);
                } else if (i == last && i > 0 && tokens.length == 1 && TRAILING_CODES.containsKey(token)) {
                    out.add(TRAILING_CODES.get(token));
                }
            }
        }
        return out;
    }

    /**
     * True when the location names a region that doesn't include India
     * ("Remote - EMEA", "Europe", "LATAM"). Asia and APAC are not on the
     * list: those include India, so they stay unknown.
     */
    public static boolean namesForeignRegion(String location) {
        if (location == null || location.isBlank()) return false;
        String lower = TextMatch.lower(location);
        for (Pattern p : FOREIGN_REGIONS.values()) {
            if (p.matcher(lower).find()) return true;
        }
        for (String seg : SEGMENT_SPLIT.split(location)) {
            for (String token : TOKEN_SPLIT.split(seg.trim())) {
                if (FOREIGN_REGION_CODES.contains(token.trim())) return true;
            }
        }
        return false;
    }

    /** A profile's city entry in canonical form: "Bangalore" → "bengaluru". Unknown cities are kept, lower-cased. */
    public static String canonicalCity(String input) {
        if (input == null || input.isBlank()) return null;
        String t = TextMatch.lower(input.trim()).replaceAll("\\s+", " ");
        Place place = CITIES.get(t);
        return place != null ? place.canonical() : t;
    }

    /**
     * A structured country value as an ATS writes it ("IN", "in", "IND",
     * "India", "United States of America", "UK") → ISO-2, or null when it
     * can't be pinned to exactly one country. Unlike the string parser this
     * trusts every code: the field is known to hold a country.
     */
    public static String toIso2(String value) {
        if (value == null || value.isBlank()) return null;
        String t = value.trim();
        String upper = t.toUpperCase(Locale.ROOT);
        if (upper.length() == 2) {
            if (upper.equals("UK")) return "GB";
            return ISO2.contains(upper) ? upper : null;
        }
        if (upper.length() == 3 && ISO3_TO_ISO2.containsKey(upper)) return ISO3_TO_ISO2.get(upper);
        if (SAFE_CODES.containsKey(upper)) return SAFE_CODES.get(upper);
        String lower = TextMatch.lower(t);
        if (COUNTRY_NAMES.containsKey(lower)) return COUNTRY_NAMES.get(lower);
        Set<String> found = new LinkedHashSet<>();
        String remaining = lower;
        for (Map.Entry<String, Pattern> e : COUNTRY_PATTERNS.entrySet()) {
            var m = e.getValue().matcher(remaining);
            if (m.find()) {
                found.add(COUNTRY_NAMES.get(e.getKey()));
                remaining = m.replaceAll(" ");
            }
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }

    /** "IN" → "India", for explanations. */
    public static String countryName(String code) {
        return new Locale("", code).getDisplayCountry(Locale.ENGLISH);
    }
}
