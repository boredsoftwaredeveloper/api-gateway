package dev.bored.gateway.filter;

import io.netty.util.NetUtil;
import org.springframework.http.server.reactive.ServerHttpRequest;

import java.net.InetSocketAddress;
import java.util.HexFormat;

/**
 * Finds the address of the caller behind the Cloud Run front end. The front end appends the address it saw to
 * {@code X-Forwarded-For}, so anything the client itself sent sits to its left: the address is the <em>last</em>
 * entry. Nothing in the gateway rewrites that header (forwarded-header handling is off), so it is read as sent.
 * Without the header the connection address is used. An IPv6 caller is keyed by its /64, not by its full address.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
public final class ClientIp {

    static final String UNKNOWN = "unknown";

    private ClientIp() {
    }

    public static String resolve(ServerHttpRequest request) {
        String header = request.getHeaders().getFirst("X-Forwarded-For");
        if (header == null || header.isBlank()) {
            InetSocketAddress remote = request.getRemoteAddress();
            return keyOf(remote == null || remote.getAddress() == null ? UNKNOWN : remote.getAddress().getHostAddress());
        }
        String[] hops = header.split(",");
        String last = hops[hops.length - 1].trim();
        return keyOf(last.isEmpty() ? UNKNOWN : last);
    }

    /** An IPv6 caller is keyed by its /64: one host owns a whole /64 and could rotate addresses inside it. */
    private static String keyOf(String address) {
        // Reads address literals only (no DNS lookup, whatever the string is); anything else comes back as sent.
        byte[] bytes = NetUtil.createByteArrayFromIpAddressString(address);
        return bytes != null && bytes.length == 16 ? HexFormat.of().formatHex(bytes, 0, 8) + "::/64" : address;
    }
}
