package dev.bored.gateway.filter;

import org.springframework.http.server.reactive.ServerHttpRequest;

import java.net.InetSocketAddress;

/**
 * Finds the address of the caller behind the Cloud Run front end. The front end appends the address it saw to
 * {@code X-Forwarded-For}, so anything the client itself sent sits to its left: the address is the <em>last</em>
 * entry. Nothing in the gateway rewrites that header (forwarded-header handling is off), so it is read as sent.
 * Without the header the connection address is used.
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
            return remote == null || remote.getAddress() == null ? UNKNOWN : remote.getAddress().getHostAddress();
        }
        String[] hops = header.split(",");
        String last = hops[hops.length - 1].trim();
        return last.isEmpty() ? UNKNOWN : last;
    }
}
