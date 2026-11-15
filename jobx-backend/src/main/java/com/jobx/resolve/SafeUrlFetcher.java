package com.jobx.resolve;

import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Fetches a careers page the user pasted, and nothing else.
 *
 * Deliberately does NOT use {@code WebClientConfig}'s shared builder. That one
 * is tuned for talking to five known ATS APIs on a scheduler thread — 60s
 * response timeout, 10 MB buffers, redirects wherever they lead. Here the
 * destination is chosen by whoever is typing, and a person is waiting on the
 * response, so the settings invert: short timeouts, a small buffer, and every
 * hop checked.
 *
 * The rules, in the order they matter:
 *
 *  1. http/https only. Anything else (file:, gopher:, jar:) is refused outright.
 *  2. Every address the host resolves to must be public — see
 *     {@link PrivateAddressGuard}. A host with one public and one private
 *     address is refused, not partially allowed.
 *  3. REDIRECTS ARE FOLLOWED BY HAND, and rule 2 runs again on each hop. This is
 *     the part that is easy to get wrong: leaving Netty's own redirect handling
 *     on would let a perfectly public URL bounce the request into 127.0.0.1 or a
 *     cloud metadata endpoint with no further check. Capped at three hops.
 *  4. Nothing is ever sent but a GET and a browser-ish User-Agent — no auth
 *     headers, no cookies, no request body.
 *  5. Only the exact URL given is fetched. This class never follows links on a
 *     page. {@code CompanyResolver} (URL mode only) may call it for at most
 *     three same-site careers links read off the pasted page, one hop and no
 *     further. Each of those is a separate call here, so rules 1–4 apply to
 *     every one of them.
 *
 * A failure is never an exception here: a careers page that 404s, times out or
 * refuses a server-side client is an ordinary outcome of resolution, and the
 * caller simply moves on to slug probing. Returns empty rather than throwing.
 *
 * DNS rebinding (security audit 2026-11-14 #5): the check in
 * requirePublicHttpTarget only exists to give hop 0 a clear 400. The guard that
 * actually protects the connection is {@link GuardedAddressResolverGroup},
 * the Netty client's resolver. It applies PrivateAddressGuard to the very
 * lookup the connection uses, so a record that answers "public" to the
 * pre-check and "private" to the connect is refused rather than dialled.
 * Network-level egress rules are still worth having as defence in depth.
 */
@Component
@Slf4j
public class SafeUrlFetcher {

    /** Enough hops for the usual apex → www → /careers chain, no more. */
    private static final int MAX_REDIRECTS = 3;

    /**
     * Careers pages are HTML. A cap well under the shared client's 10 MB keeps a
     * hostile or merely enormous response from being pulled into memory, and is
     * still several times larger than the biggest page seen in testing (Atlan,
     * 179 KB).
     */
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;

    /**
     * Netty's default of 8 KB for the whole response header block is too small
     * for real careers sites: Accenture sends a single 8.7 KB
     * Content-Security-Policy line, and the fetch failed with "HTTP header is
     * larger than 8192 bytes" before the body was read. 64 KB covers large CSPs
     * and cookie sets while still bounding what a hostile server can make us
     * buffer.
     */
    static final int MAX_HEADER_BYTES = 64 * 1024;

    /**
     * Some careers sites serve a bot-flavoured page — or a 403 — to a client
     * with no User-Agent. Identifying as a browser is about getting the same
     * HTML a user would see, not about hiding: the fetch happens once, on that
     * user's own request, for a URL they typed.
     */
    public static final String USER_AGENT =
            "Mozilla/5.0 (compatible; Jobx/1.0; +https://github.com/jobx)";

    private final WebClient webClient;
    private final Duration responseTimeout;

    public SafeUrlFetcher(
            @Value("${jobx.resolve.connect-timeout-ms:5000}") int connectTimeoutMs,
            @Value("${jobx.resolve.response-timeout-ms:10000}") int responseTimeoutMs) {

        this.responseTimeout = Duration.ofMillis(responseTimeoutMs);

        HttpClient httpClient = HttpClient.create()
                // Rule 2 at connect time, not just before it (DNS rebinding).
                .resolver(GuardedAddressResolverGroup.INSTANCE)
                // Rule 3: off on purpose. Redirects are followed in fetch(), so
                // that every hop goes through the address check.
                .followRedirect(false)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeoutMs)
                .responseTimeout(this.responseTimeout)
                .httpResponseDecoder(spec -> spec.maxHeaderSize(MAX_HEADER_BYTES))
                .doOnConnected(conn -> conn.addHandlerLast(
                        new ReadTimeoutHandler(responseTimeoutMs, TimeUnit.MILLISECONDS)));

        this.webClient = WebClient.builder()
                .clientConnector(new org.springframework.http.client.reactive.ReactorClientHttpConnector(httpClient))
                .codecs(c -> c.defaultCodecs().maxInMemorySize(MAX_BODY_BYTES))
                .defaultHeader(HttpHeaders.USER_AGENT, USER_AGENT)
                .defaultHeader(HttpHeaders.ACCEPT, "text/html,application/xhtml+xml,*/*;q=0.8")
                .build();
    }

    /**
     * The page body at {@code url}, or empty if it could not be fetched safely.
     *
     * @throws UnsafeUrlException only when the URL THE CALLER GAVE is one Jobx
     *                            refuses to request at all — a non-HTTP scheme
     *                            or a non-public address. That is worth telling
     *                            the user apart from "we looked and found
     *                            nothing". A redirect that leads somewhere
     *                            refused is not: the site chose that target,
     *                            not the user, so it is an ordinary dead end.
     */
    public Optional<String> fetch(String url) {
        return fetchPage(url).map(FetchedPage::body);
    }

    /**
     * As {@link #fetch}, plus the URL the page was finally served from after any
     * redirects. A caller reading links off the page needs that, not the URL it
     * asked for: {@code razorpay.com/careers} may land on
     * {@code www.razorpay.com/careers/}, and relative links and same-site checks
     * must be resolved against where the HTML actually came from.
     *
     * @throws UnsafeUrlException under exactly the same conditions as {@link #fetch}
     */
    public Optional<FetchedPage> fetchPage(String url) {
        return follow(url)
                .filter(served -> served.status() >= 200 && served.status() < 300 && served.body() != null)
                .map(served -> new FetchedPage(served.finalUri(), served.body()));
    }

    /**
     * As {@link #fetchPage}, but a non-2xx answer is returned with its status
     * instead of being folded into "empty". For callers whose rules depend on
     * the status, such as robots.txt (RFC 9309: a 4xx means "no rules", a 5xx
     * means "assume everything is disallowed"). Empty still means no answer at
     * all: a network error, a timeout, or a redirect we won't follow.
     *
     * @throws UnsafeUrlException under exactly the same conditions as {@link #fetch}
     */
    public Optional<StatusPage> fetchStatus(String url) {
        return follow(url).map(served -> new StatusPage(served.status(), served.body()));
    }

    /**
     * As {@link #fetchStatus}, plus the URL the answer finally came from. For a
     * fetcher that polls a board on a customer-owned host (Avature): it needs
     * the status to tell a dead board from a failed fetch, and the final URL
     * to refuse a redirect that took it to another host.
     *
     * @throws UnsafeUrlException under exactly the same conditions as {@link #fetch}
     */
    public Optional<ServedPage> fetchServed(String url) {
        return follow(url);
    }

    /** The final answer after following redirects by hand, re-checking every hop. */
    private Optional<ServedPage> follow(String url) {
        URI current = parse(url);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            try {
                requirePublicHttpTarget(current);
            } catch (UnsafeUrlException e) {
                // Hop 0 is the URL the user typed, and the one they can fix. A
                // later hop is a target the site chose, so blaming their input
                // for it would be both confusing and wrong. The refusal is
                // still logged inside the guard either way.
                if (hop == 0) {
                    throw e;
                }
                log.debug("Redirect from {} led to {}, which we won't fetch: {}",
                        url, current, e.getMessage());
                return Optional.empty();
            }

            Response response;
            try {
                response = exchange(current);
            } catch (Exception e) {
                log.debug("Careers page fetch failed for {}: {}", current, e.toString());
                return Optional.empty();
            }
            if (response == null) {
                return Optional.empty();
            }
            if (!response.redirect()) {
                return Optional.of(new ServedPage(current, response.status(), response.body()));
            }

            Optional<URI> next = nextHop(current, response.location());
            if (next.isEmpty()) {
                log.debug("Unusable Location header from {}: [{}]", current, response.location());
                return Optional.empty();
            }
            current = next.get();
        }

        log.debug("Gave up on {} after {} redirects", url, MAX_REDIRECTS);
        return Optional.empty();
    }

    /**
     * Where a {@code Location} header points, resolved against the URL we just
     * asked — or empty when the header is one we can't use.
     *
     * {@link URI#resolve(String)} parses the header, so a value carrying a raw
     * space, a malformed escape pair or an unclosed IPv6 bracket throws
     * {@link IllegalArgumentException}. A careers site sending one of those is
     * an ordinary bad outcome of resolution, not a Jobx defect, and this class
     * answers every bad outcome with empty rather than an exception. A blank
     * header gets the same answer: it resolves back to the page we are already
     * on, so following it would re-request it until the hop cap gave up.
     */
    static Optional<URI> nextHop(URI current, String location) {
        if (location == null || location.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(current.resolve(location.trim()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private Response exchange(URI uri) {
        return webClient.get()
                .uri(uri)
                .exchangeToMono(response -> {
                    // 3xx is handled here rather than by the client, so the next
                    // hop can be re-checked before it is requested.
                    int status = response.statusCode().value();
                    if (response.statusCode().is3xxRedirection()) {
                        String location = response.headers().asHttpHeaders().getFirst(HttpHeaders.LOCATION);
                        return response.releaseBody()
                                .then(Mono.just(new Response(status, null, location, true)));
                    }
                    if (!response.statusCode().is2xxSuccessful()) {
                        return response.releaseBody().then(Mono.just(new Response(status, null, null, false)));
                    }
                    return response.bodyToMono(String.class)
                            .map(body -> new Response(status, body, null, false));
                })
                .block(responseTimeout.plusSeconds(2));
    }

    private URI parse(String url) {
        String candidate = url == null ? "" : url.trim();
        if (candidate.isEmpty()) {
            throw new UnsafeUrlException("no URL given");
        }
        // Users paste "razorpay.com/jobs" as often as a full URL.
        if (!candidate.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) {
            candidate = "https://" + candidate;
        }
        try {
            return URI.create(candidate);
        } catch (IllegalArgumentException e) {
            throw new UnsafeUrlException("that doesn't look like a web address");
        }
    }

    private void requirePublicHttpTarget(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new UnsafeUrlException("only http and https links can be checked");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new UnsafeUrlException("that doesn't look like a web address");
        }

        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new UnsafeUrlException("we couldn't find the site at " + host);
        }

        // Every address, not just the first: a host that resolves to one public
        // and one private address is not a host we will fetch.
        for (InetAddress address : addresses) {
            if (PrivateAddressGuard.isBlocked(address)) {
                log.info("Refused resolve fetch of {} — {} is not a public address", host, address);
                throw new UnsafeUrlException("that address is not on the public internet");
            }
        }
    }

    /** A fetched page and the URL it was finally served from, after redirects. */
    public record FetchedPage(URI finalUri, String body) {
    }

    /** A final (non-redirect) answer: its status, and its body when it was a 2xx. */
    public record StatusPage(int status, String body) {
    }

    /**
     * Where the redirect chain ended, and what was answered there. The body is
     * set only for a 2xx answer.
     */
    public record ServedPage(URI finalUri, int status, String body) {
    }

    /** One exchange: a redirect (with its target) or a final answer. */
    private record Response(int status, String body, String location, boolean redirect) {
    }

    /** The URL is one Jobx will not request at all. Surfaces to the user as a 400. */
    public static class UnsafeUrlException extends RuntimeException {
        public UnsafeUrlException(String message) {
            super(message);
        }
    }
}
