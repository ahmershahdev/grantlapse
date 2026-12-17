package dev.ahmershah.grantlapse.operator;

import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@Provider
@DecisionProtection
public class DecisionGuard implements ContainerRequestFilter {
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
    String site = request.getHeaderString("Sec-Fetch-Site");
    if (site != null && !"same-origin".equals(site) && !"none".equals(site)) {
      request.abortWith(Response.status(403).header("Cache-Control", "no-store").build());
      return;
    }
    long seconds = Math.floorDiv(System.nanoTime(), 1_000_000_000L);
    if (!allow(connection.remoteAddress().host(), seconds)) {
      request.abortWith(
          Response.status(429)
              .header("Retry-After", 60 - Math.floorMod(seconds, 60))
              .header("Cache-Control", "no-store")
              .build());
    }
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
