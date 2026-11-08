package com.jobx.crawler;

import com.jobx.resolve.SafeUrlFetcher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * robots.txt for CUSTOM careers pages. The crawler fetches a page on a schedule,
 * forever, so it asks first; an ATS API is a published integration point and is
 * not checked here.
 *
 * The file is fetched through {@link SafeUrlFetcher} like every other CUSTOM
 * request, and cached for 24 hours per scheme + host. What the answer means
 * follows RFC 9309 section 2.3.1:
 * <ul>
 *   <li>2xx: the rules in the file;</li>
 *   <li>4xx (no robots.txt): everything is allowed;</li>
 *   <li>5xx or 429 (the server is failing): everything is disallowed. That
 *       verdict is cached for only {@link #ERROR_TTL}, so a site that was down
 *       for a few minutes is not refused for a whole day;</li>
 *   <li>no answer at all (timeout, network error, a redirect we won't follow):
 *       allowed. The RFC would have us disallow here too, but that would turn
 *       every slow robots.txt into a FAILED board; the page fetch that follows
 *       goes through the same guard and fails on its own if the site is
 *       really down.</li>
 * </ul>
 *
 * Matching follows RFC 9309: the group naming our product token ("jobx") wins
 * over {@code *}; consecutive {@code User-agent} lines share one group; the
 * longest matching rule wins and {@code Allow} wins a tie; {@code *} and a
 * trailing {@code $} are supported in paths.
 */
@Component
@Slf4j
public class RobotsTxt {

    /** Our product token, as it appears in SafeUrlFetcher's User-Agent. */
    static final String AGENT = "jobx";

    private static final Duration TTL = Duration.ofHours(24);

    /** How long a "server error, so disallow everything" verdict is trusted. */
    static final Duration ERROR_TTL = Duration.ofHours(1);

    private final SafeUrlFetcher safeUrlFetcher;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    @Autowired
    public RobotsTxt(SafeUrlFetcher safeUrlFetcher) {
        this(safeUrlFetcher, Clock.systemUTC());
    }

    RobotsTxt(SafeUrlFetcher safeUrlFetcher, Clock clock) {
        this.safeUrlFetcher = safeUrlFetcher;
        this.clock = clock;
    }

    private record Cached(Rules rules, Instant expiresAt) {
    }

    /** Rules plus how long to keep them. */
    private record Loaded(Rules rules, Duration ttl) {
    }

    /** Whether the site's robots.txt lets JobX fetch this URL. Never throws. */
    public boolean isAllowed(URI uri) {
        if (uri == null || uri.getHost() == null || uri.getScheme() == null) {
            return false;
        }
        String origin = uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
        Instant now = clock.instant();
        Cached cached = cache.get(origin);
        if (cached == null || !now.isBefore(cached.expiresAt())) {
            Loaded loaded = load(origin);
            cached = new Cached(loaded.rules(), now.plus(loaded.ttl()));
            cache.put(origin, cached);
        }
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        if (uri.getRawQuery() != null) {
            path = path + "?" + uri.getRawQuery();
        }
        return cached.rules().allows(path);
    }

    private Loaded load(String origin) {
        Optional<SafeUrlFetcher.StatusPage> answer;
        try {
            answer = safeUrlFetcher.fetchStatus(origin + "/robots.txt");
        } catch (RuntimeException e) {
            log.debug("robots.txt for {} unreadable, treating as allow-all: {}", origin, e.toString());
            return new Loaded(Rules.ALLOW_ALL, TTL);
        }
        if (answer.isEmpty()) {
            return new Loaded(Rules.ALLOW_ALL, TTL);
        }
        int status = answer.get().status();
        if (status >= 500 || status == 429) {
            log.info("robots.txt for {} answered {}: treating the site as disallowed for {}",
                    origin, status, ERROR_TTL);
            return new Loaded(Rules.DISALLOW_ALL, ERROR_TTL);
        }
        if (status >= 200 && status < 300 && answer.get().body() != null) {
            return new Loaded(Rules.parse(answer.get().body(), AGENT), TTL);
        }
        return new Loaded(Rules.ALLOW_ALL, TTL);
    }

    /** The rules that apply to one user agent. Pure, so it is tested on text directly. */
    record Rules(List<Rule> rules) {

        static final Rules ALLOW_ALL = new Rules(List.of());

        /** An empty pattern matches every path, so this refuses everything. */
        static final Rules DISALLOW_ALL = new Rules(List.of(new Rule(false, Pattern.compile(""), 0)));

        record Rule(boolean allow, Pattern pattern, int length) {
        }

        boolean allows(String path) {
            Rule best = null;
            for (Rule rule : rules) {
                if (rule.pattern().matcher(path).lookingAt()
                        && (best == null || rule.length() > best.length()
                        || (rule.length() == best.length() && rule.allow() && !best.allow()))) {
                    best = rule;
                }
            }
            return best == null || best.allow();
        }

        static Rules parse(String text, String agent) {
            List<Rule> specific = null;
            List<Rule> wildcard = null;

            List<String> groupAgents = new ArrayList<>();
            List<Rule> groupRules = new ArrayList<>();
            boolean lastWasAgent = false;

            for (String rawLine : (text + "\nuser-agent: __end__").split("\\r?\\n")) {
                String line = rawLine.replaceFirst("#.*$", "").trim();
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String field = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();

                if (field.equals("user-agent")) {
                    if (!lastWasAgent && !groupAgents.isEmpty()) {
                        // A new group starts: file the finished one.
                        for (String a : groupAgents) {
                            String name = a.toLowerCase(Locale.ROOT);
                            if (name.equals("*")) {
                                wildcard = merge(wildcard, groupRules);
                            } else if (name.equals(agent) || name.startsWith(agent + "/")) {
                                specific = merge(specific, groupRules);
                            }
                        }
                        groupAgents = new ArrayList<>();
                        groupRules = new ArrayList<>();
                    }
                    groupAgents.add(value);
                    lastWasAgent = true;
                } else if (field.equals("allow") || field.equals("disallow")) {
                    lastWasAgent = false;
                    if (value.isEmpty()) {
                        continue; // "Disallow:" with no path allows everything
                    }
                    groupRules.add(new Rule(field.equals("allow"), compile(value), value.length()));
                } else {
                    lastWasAgent = false;
                }
            }
            List<Rule> chosen = specific != null ? specific : wildcard;
            return chosen == null ? ALLOW_ALL : new Rules(List.copyOf(chosen));
        }

        private static List<Rule> merge(List<Rule> into, List<Rule> rules) {
            List<Rule> merged = into == null ? new ArrayList<>() : into;
            merged.addAll(rules);
            return merged;
        }

        private static Pattern compile(String path) {
            boolean anchored = path.endsWith("$");
            String body = anchored ? path.substring(0, path.length() - 1) : path;
            String[] parts = body.split("\\*", -1);
            StringBuilder regex = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    regex.append(".*");
                }
                regex.append(Pattern.quote(parts[i]));
            }
            return Pattern.compile(regex + (anchored ? "$" : ""));
        }
    }
}
