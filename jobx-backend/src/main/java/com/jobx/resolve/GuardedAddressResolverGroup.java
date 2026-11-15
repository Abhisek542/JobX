package com.jobx.resolve;

import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.resolver.InetNameResolver;
import io.netty.resolver.InetSocketAddressResolver;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Promise;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/**
 * The DNS resolver {@link SafeUrlFetcher}'s Netty client connects through.
 * Closes the DNS-rebinding gap (security audit 2026-11-14 #5).
 *
 * The fetcher's own pre-check resolves the host, and before this class Netty
 * then resolved it a second time to connect. A record with a very short TTL
 * could answer the first lookup with a public address and the second with
 * 127.0.0.1 or a metadata endpoint. Now the lookup Netty connects with runs
 * {@link PrivateAddressGuard} itself: if any address is blocked, the lookup
 * fails and nothing is dialled. The address that is checked is the one that
 * is used.
 *
 * Because the URI is untouched, TLS SNI, certificate checks and the Host header
 * all still name the real host, which pinning an IP into the URL would break.
 *
 * Resolution is a blocking JDK lookup, the same as Netty's own
 * {@code DefaultNameResolver}.
 */
final class GuardedAddressResolverGroup extends AddressResolverGroup<InetSocketAddress> {

    static final GuardedAddressResolverGroup INSTANCE = new GuardedAddressResolverGroup();

    private GuardedAddressResolverGroup() {
    }

    @Override
    protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
        return new InetSocketAddressResolver(executor, new GuardedNameResolver(executor));
    }

    /** Resolves like the JDK, then refuses the whole answer if any address is non-public. */
    static List<InetAddress> resolveGuarded(String host) throws UnknownHostException {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        for (InetAddress address : addresses) {
            if (PrivateAddressGuard.isBlocked(address)) {
                throw new UnknownHostException(
                        "refused: " + host + " resolved to non-public address " + address.getHostAddress());
            }
        }
        return Arrays.asList(addresses);
    }

    private static final class GuardedNameResolver extends InetNameResolver {

        GuardedNameResolver(EventExecutor executor) {
            super(executor);
        }

        @Override
        protected void doResolve(String host, Promise<InetAddress> promise) {
            try {
                promise.setSuccess(resolveGuarded(host).get(0));
            } catch (UnknownHostException | RuntimeException e) {
                promise.setFailure(e);
            }
        }

        @Override
        protected void doResolveAll(String host, Promise<List<InetAddress>> promise) {
            try {
                promise.setSuccess(resolveGuarded(host));
            } catch (UnknownHostException | RuntimeException e) {
                promise.setFailure(e);
            }
        }
    }
}
