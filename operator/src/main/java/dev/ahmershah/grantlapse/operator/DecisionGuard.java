package dev.ahmershah.grantlapse.operator;

import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@Provider
@DecisionProtection
public class DecisionGuard implements ContainerRequestFilter, ContainerResponseFilter {
  @Context HttpServerRequest connection;
  private final int peerLimit;
  private final int totalLimit;
  private final Map<String, Integer> peers = new HashMap<>();
  private long window = Long.MIN_VALUE;
  private int total;

  public DecisionGuard(
      @ConfigProperty(name = "grantlapse.auth.peer-limit", defaultValue = "120") int peerLimit,
      @ConfigProperty(name = "grantlapse.auth.total-limit", defaultValue = "1200") int totalLimit) {
    if (peerLimit < 1 || totalLimit < 1 || totalLimit > 100000) {
      throw new IllegalArgumentException("Invalid decision request limits");
    }
    this.peerLimit = peerLimit;
    this.totalLimit = totalLimit;
  }

  @Override
  public void filter(ContainerRequestContext request) {
    long seconds = Math.floorDiv(System.nanoTime(), 1_000_000_000L);
    if (!allow(connection.remoteAddress().host(), seconds)) {
      request.abortWith(
          Response.status(429)
              .header("Retry-After", 60 - Math.floorMod(seconds, 60))
              .header("Cache-Control", "no-store")
              .build());
      return;
    }
    String site = request.getHeaderString("Sec-Fetch-Site");
    if ((site != null && !"same-origin".equals(site) && !"none".equals(site))
        || !trustedOrigin(request.getHeaderString("Origin"), request.getUriInfo().getBaseUri())) {
      request.abortWith(Response.status(403).header("Cache-Control", "no-store").build());
    }
  }

  static boolean trustedOrigin(String header, URI target) {
    if (header == null) return true;
    try {
      var origin = URI.create(header);
      return origin.getHost() != null
          && target.getHost() != null
          && target.getScheme().equalsIgnoreCase(origin.getScheme())
          && target.getHost().equalsIgnoreCase(origin.getHost())
          && origin.getRawUserInfo() == null
          && origin.getRawPath().isEmpty()
          && origin.getRawQuery() == null
          && origin.getRawFragment() == null
          && port(origin) == port(target);
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  private static int port(URI uri) {
    if (uri.getPort() != -1) return uri.getPort();
    return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
  }

  @Override
  public void filter(ContainerRequestContext request, ContainerResponseContext response) {
    response.getHeaders().putSingle("Cache-Control", "no-store");
    response.getHeaders().putSingle("X-Content-Type-Options", "nosniff");
  }

  synchronized boolean allow(String peer, long seconds) {
    long current = Math.floorDiv(seconds, 60);
    if (current != window) {
      peers.clear();
      total = 0;
      window = current;
    }
    int count = peers.getOrDefault(peer, 0);
    if (count >= peerLimit || total >= totalLimit) {
      return false;
    }
    peers.put(peer, count + 1);
    total++;
    return true;
  }
}
