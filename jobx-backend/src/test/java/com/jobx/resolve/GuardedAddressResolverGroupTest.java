package com.jobx.resolve;

import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.resolver.AddressResolver;
import io.netty.util.concurrent.Future;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.UnknownHostException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The connect-time half of the SSRF guard (security audit #5). IP literals keep
 * this socket- and DNS-free: the JDK "resolves" them without a lookup.
 */
class GuardedAddressResolverGroupTest {

    @Test
    void refusesNonPublicAddresses() {
        for (String host : new String[]{"127.0.0.1", "10.0.0.5", "169.254.169.254", "::1", "192.168.1.1"}) {
            assertThatThrownBy(() -> GuardedAddressResolverGroup.resolveGuarded(host))
                    .as(host)
                    .isInstanceOf(UnknownHostException.class);
        }
    }

    @Test
    void allowsPublicAddresses() throws Exception {
        assertThat(GuardedAddressResolverGroup.resolveGuarded("8.8.8.8"))
                .extracting(a -> a.getHostAddress())
                .containsExactly("8.8.8.8");
    }

    @Test
    void theNettyResolverTheClientConnectsThroughAppliesTheGuard() throws Exception {
        NioEventLoopGroup group = new NioEventLoopGroup(1);
        try {
            AddressResolver<InetSocketAddress> resolver =
                    GuardedAddressResolverGroup.INSTANCE.getResolver(group.next());

            Future<InetSocketAddress> blocked =
                    resolver.resolve(InetSocketAddress.createUnresolved("127.0.0.1", 80)).await();
            assertThat(blocked.isSuccess()).isFalse();
            assertThat(blocked.cause()).isInstanceOf(UnknownHostException.class);

            Future<InetSocketAddress> allowed =
                    resolver.resolve(InetSocketAddress.createUnresolved("8.8.8.8", 443)).await();
            assertThat(allowed.isSuccess()).isTrue();
            assertThat(allowed.getNow().getAddress().getHostAddress()).isEqualTo("8.8.8.8");
        } finally {
            group.shutdownGracefully().await();
        }
    }
}
