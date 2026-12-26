package dev.bored.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpTest {

    @Test
    void usesTheLastHopBecauseEverythingLeftOfItIsClientControlled() {
        var request = MockServerHttpRequest.get("/").header("X-Forwarded-For", "6.6.6.6, 10.0.0.1, 203.0.113.9").build();

        assertThat(ClientIp.resolve(request)).isEqualTo("203.0.113.9");
    }

    @Test
    void fallsBackToTheConnectionAddress() {
        var request = MockServerHttpRequest.get("/").remoteAddress(new InetSocketAddress("198.51.100.7", 4000)).build();

        assertThat(ClientIp.resolve(request)).isEqualTo("198.51.100.7");
    }

    @Test
    void isUnknownWithoutAnyAddress() {
        assertThat(ClientIp.resolve(MockServerHttpRequest.get("/").build())).isEqualTo(ClientIp.UNKNOWN);
        assertThat(ClientIp.resolve(MockServerHttpRequest.get("/").header("X-Forwarded-For", "1.2.3.4, ").build()))
                .isEqualTo(ClientIp.UNKNOWN);
    }

    @Test
    void addressesOfOneIpv6Slash64ShareOneKey() {
        String key = ClientIp.resolve(forwardedFor("2001:db8:0:1::1"));

        assertThat(ClientIp.resolve(forwardedFor("2001:db8:0:1:ffff:ffff:ffff:ffff"))).isEqualTo(key);
        assertThat(ClientIp.resolve(forwardedFor("2001:db8:0:2::1"))).isNotEqualTo(key);
    }

    @Test
    void theConnectionAddressOfAnIpv6CallerIsKeyedTheSameWay() {
        var request = MockServerHttpRequest.get("/").remoteAddress(new InetSocketAddress("2001:db8:0:1::7", 4000)).build();

        assertThat(ClientIp.resolve(request)).isEqualTo(ClientIp.resolve(forwardedFor("2001:db8:0:1::99")));
    }

    @Test
    void somethingThatIsNoAddressComesBackAsSent() {
        assertThat(ClientIp.resolve(forwardedFor("not-an-ip:80"))).isEqualTo("not-an-ip:80");
    }

    @Test
    void addressesWithAnAllZeroPrefixAreNotFoldedIntoOneKey() {
        for (String address : new String[] {"::1", "::ffff:203.0.113.9", "::ffff:198.51.100.7"}) {
            assertThat(ClientIp.resolve(forwardedFor(address))).isEqualTo(address);
        }
    }

    private static MockServerHttpRequest forwardedFor(String address) {
        return MockServerHttpRequest.get("/").header("X-Forwarded-For", address).build();
    }
}
