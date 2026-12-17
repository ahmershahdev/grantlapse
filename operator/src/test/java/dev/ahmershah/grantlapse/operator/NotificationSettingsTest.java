package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class NotificationSettingsTest {
  @Test
  void requiresHttpsAndSignsTheExactPayload() throws Exception {
    var secret = Optional.of("12345678901234567890123456789012");
    var settings =
        new NotificationSettings(
            Optional.of("https://example.test/webhook"),
            secret,
            Optional.of("fixture@example.test"));
    assertEquals(List.of("webhook", "email"), settings.channels());
    assertEquals(
        "59d8d116e2d03e7af21e03af5ee56fd0ce1712700dd8490147b6422135890c3b",
        settings.signature("fixture", "1700000000", "payload"));
    assertTrue(
        new NotificationSettings(Optional.of("http://example.test"), secret, Optional.empty())
            .channels()
            .isEmpty());
    assertTrue(
        new NotificationSettings(
                Optional.of("https://example.test"), Optional.of("short"), Optional.empty())
            .channels()
            .isEmpty());
  }
}
