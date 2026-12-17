package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DecisionGuardTest {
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
