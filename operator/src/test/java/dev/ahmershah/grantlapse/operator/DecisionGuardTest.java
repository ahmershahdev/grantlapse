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
}
