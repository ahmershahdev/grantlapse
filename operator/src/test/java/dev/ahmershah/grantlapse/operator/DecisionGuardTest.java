package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DecisionGuardTest {
  @Test
  void checksOriginAgainstTheActualTarget() {
    var target = URI.create("https://operator.example.test:443/v1/");
    assertTrue(DecisionGuard.trustedOrigin(null, target));
    assertTrue(DecisionGuard.trustedOrigin("https://operator.example.test", target));
    assertTrue(DecisionGuard.trustedOrigin("https://OPERATOR.example.test:443", target));
    for (String origin :
        java.util.List.of(
            "null",
            "http://operator.example.test",
            "https://elsewhere.test",
            "https://operator.example.test:8443",
            "https://operator.example.test/path",
            "https://user@operator.example.test",
            "https://operator.example.test?x=1",
            "https://operator.example.test#fragment",
            "https://operator.example.test https://elsewhere.test")) {
      assertFalse(DecisionGuard.trustedOrigin(origin, target), origin);
    }
  }

  @Test
  void boundsConcurrentRequestsPerPeerAndAcrossTheReplica() {
    var guard = new DecisionGuard(4, 6);
    assertEquals(
        4, IntStream.range(0, 32).parallel().filter(i -> guard.allow("fixture", 119)).count());
    assertTrue(guard.allow("other", 119));
    assertTrue(guard.allow("third", 119));
    assertFalse(guard.allow("fourth", 119));
    assertTrue(guard.allow("fixture", 120));
    assertTrue(guard.allow("fourth", 120));
  }

  @Test
  void rejectsInvalidLimitsAndNonHttpTargets() {
    assertThrows(IllegalArgumentException.class, () -> new DecisionGuard(0, 1));
    assertThrows(IllegalArgumentException.class, () -> new DecisionGuard(1, 0));
    assertThrows(IllegalArgumentException.class, () -> new DecisionGuard(1, 100001));
    assertFalse(
        DecisionGuard.trustedOrigin("https://operator.example.test", URI.create("urn:fixture")));
    assertTrue(
        DecisionGuard.trustedOrigin(
            "http://operator.example.test", URI.create("http://operator.example.test:80/v1/")));
  }

  @Test
  void enforcesOriginAndRateLimitsThroughTheHttpFilter() {
    var guard = new DecisionGuard(20, 40);
    guard.connection = connection();
    var response = new java.util.concurrent.atomic.AtomicReference<jakarta.ws.rs.core.Response>();
    for (var site : java.util.List.of("same-origin", "none")) {
      guard.filter(request(site, "https://operator.example.test", response));
      assertNull(response.get());
    }
    guard.filter(request(null, null, response));
    assertNull(response.get());
    guard.filter(request("cross-site", "https://operator.example.test", response));
    assertEquals(403, response.get().getStatus());
    response.set(null);
    guard.filter(request("same-origin", "https://attacker.example.test", response));
    assertEquals(403, response.get().getStatus());
    response.set(null);
    var constrained = new DecisionGuard(1, 1);
    constrained.connection = connection();
    for (int i = 0; i < 3 && response.get() == null; i++) {
      constrained.filter(request(null, null, response));
    }
    assertEquals(429, response.get().getStatus());
    assertEquals("no-store", response.get().getHeaderString("Cache-Control"));
    int retry = Integer.parseInt(response.get().getHeaderString("Retry-After"));
    assertTrue(retry >= 1 && retry <= 60);
    var headers = new jakarta.ws.rs.core.MultivaluedHashMap<String, Object>();
    var transport =
        proxy(
            jakarta.ws.rs.container.ContainerResponseContext.class,
            (object, method, args) ->
                switch (method.getName()) {
                  case "getHeaders" -> headers;
                  default -> throw new UnsupportedOperationException(method.getName());
                });
    guard.filter(request(null, null, response), transport);
    assertEquals("no-store", headers.getFirst("Cache-Control"));
    assertEquals("nosniff", headers.getFirst("X-Content-Type-Options"));
  }

  private static io.vertx.core.http.HttpServerRequest connection() {
    return proxy(
        io.vertx.core.http.HttpServerRequest.class,
        (object, method, args) ->
            switch (method.getName()) {
              case "remoteAddress" ->
                  io.vertx.core.net.SocketAddress.inetSocketAddress(443, "192.0.2.1");
              default -> throw new UnsupportedOperationException(method.getName());
            });
  }

  private static jakarta.ws.rs.container.ContainerRequestContext request(
      String site,
      String origin,
      java.util.concurrent.atomic.AtomicReference<jakarta.ws.rs.core.Response> response) {
    var uri =
        proxy(
            jakarta.ws.rs.core.UriInfo.class,
            (object, method, args) ->
                switch (method.getName()) {
                  case "getBaseUri" -> URI.create("https://operator.example.test/v1/");
                  default -> throw new UnsupportedOperationException(method.getName());
                });
    return proxy(
        jakarta.ws.rs.container.ContainerRequestContext.class,
        (object, method, args) ->
            switch (method.getName()) {
              case "getHeaderString" ->
                  switch ((String) args[0]) {
                    case "Sec-Fetch-Site" -> site;
                    case "Origin" -> origin;
                    default -> throw new UnsupportedOperationException((String) args[0]);
                  };
              case "getUriInfo" -> uri;
              case "abortWith" -> {
                response.set((jakarta.ws.rs.core.Response) args[0]);
                yield null;
              }
              default -> throw new UnsupportedOperationException(method.getName());
            });
  }

  private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
    return type.cast(
        java.lang.reflect.Proxy.newProxyInstance(
            type.getClassLoader(), new Class<?>[] {type}, handler));
  }
}
