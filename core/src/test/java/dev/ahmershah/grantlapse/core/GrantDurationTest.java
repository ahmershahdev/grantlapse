package dev.ahmershah.grantlapse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class GrantDurationTest {
  @Test
  void retainsRequestedDuration() {
    var hour = Duration.ofHours(1);
    assertEquals(hour, new GrantDuration(hour).value());
  }

  @Test
  void rejectsEmptyAndNegativeDurations() {
    assertThrows(NullPointerException.class, () -> new GrantDuration(null));
    assertThrows(IllegalArgumentException.class, () -> new GrantDuration(Duration.ZERO));
    assertThrows(IllegalArgumentException.class, () -> new GrantDuration(Duration.ofMinutes(-1)));
  }
}
