package dev.ahmershah.grantlapse.operator;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class NotificationTransportTest {
  @TempDir Path temporary;

  @Test
  void sendsSignedWebhookOverVerifiedTlsAndDoesNotFollowRedirects() throws Exception {
    var previous = SSLContext.getDefault();
    var context = localTls();
    var server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
    server.setHttpsConfigurator(new HttpsConfigurator(context));
    String url = "https://localhost:" + server.getAddress().getPort();
    String secret = UUID.randomUUID().toString();
    var settings =
        new NotificationSettings(
            Optional.of(url + "/events"), Optional.of(secret), Optional.empty());
    var status = new AtomicInteger(204);
    var count = new AtomicInteger();
    var payload = new AtomicReference<String>();
    var signatureValid = new AtomicReference<>(false);
    server.createContext(
        "/events",
        exchange -> {
          count.incrementAndGet();
          String body =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          payload.set(body);
          String id = exchange.getRequestHeaders().getFirst("X-GrantLapse-Event");
          String timestamp = exchange.getRequestHeaders().getFirst("X-GrantLapse-Timestamp");
          String signature = exchange.getRequestHeaders().getFirst("X-GrantLapse-Signature");
          try {
            signatureValid.set(settings.signature(id, timestamp, body).equals(signature));
          } catch (java.security.GeneralSecurityException invalid) {
            signatureValid.set(false);
          }
          if (status.get() == 302)
            exchange.getResponseHeaders().set("Location", url + "/unexpected");
          exchange.sendResponseHeaders(status.get(), -1);
          exchange.close();
        });
    server.createContext(
        "/unexpected",
        exchange -> {
          count.incrementAndGet();
          exchange.sendResponseHeaders(204, -1);
          exchange.close();
        });
    server.start();
    SSLContext.setDefault(context);
    try {
      var worker =
          new NotificationWorker(
              null, null, settings, new ObjectMapper(), messages -> fail("Unexpected email"));
      var delivery = delivery("webhook");
      assertTrue(worker.send(delivery));
      assertTrue(signatureValid.get());
      assertTrue(payload.get().contains(delivery.id().toString()));
      assertFalse(payload.get().contains("password"));
      status.set(302);
      assertFalse(worker.send(delivery));
      assertEquals(2, count.get());
      status.set(500);
      assertFalse(worker.send(delivery));
      assertEquals(3, count.get());
      Thread.currentThread().interrupt();
      try {
        assertFalse(worker.send(delivery));
        assertTrue(Thread.currentThread().isInterrupted());
      } finally {
        Thread.interrupted();
      }
    } finally {
      SSLContext.setDefault(previous);
      server.stop(0);
    }
  }

  @Test
  void handlesTransportFailuresAndDisabledOutbox() {
    var settings =
        new NotificationSettings(
            Optional.empty(), Optional.empty(), Optional.of("fixture@example.test"));
    var failing =
        new NotificationWorker(
            null,
            null,
            settings,
            new ObjectMapper(),
            messages -> {
              throw new IllegalStateException("Fixture mail unavailable");
            });
    assertFalse(failing.send(delivery("email")));
    assertFalse(failing.send(delivery("webhook")));
    var disabled =
        new AuditStore(null, null, null) {
          @Override
          boolean enabled() {
            return false;
          }
        };
    assertDoesNotThrow(
        () -> new NotificationWorker(disabled, null, settings, new ObjectMapper(), null).deliver());
    var enabled =
        new AuditStore(null, null, null) {
          @Override
          boolean enabled() {
            return true;
          }
        };
    var empty = new NotificationSettings(Optional.empty(), Optional.empty(), Optional.empty());
    assertDoesNotThrow(
        () -> new NotificationWorker(enabled, null, empty, new ObjectMapper(), null).deliver());
  }

  private SSLContext localTls() throws Exception {
    Path keyStore = temporary.resolve("fixture.p12");
    String password = UUID.randomUUID().toString();
    String executable =
        System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
    var command =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair",
                "-alias",
                "fixture",
                "-dname",
                "CN=localhost",
                "-ext",
                "SAN=dns:localhost",
                "-keyalg",
                "RSA",
                "-validity",
                "1",
                "-storetype",
                "PKCS12",
                "-keystore",
                keyStore.toString(),
                "-storepass",
                password,
                "-keypass",
                password,
                "-noprompt")
            .redirectErrorStream(true)
            .start();
    assertTrue(command.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
    assertEquals(0, command.exitValue());
    var keys = KeyStore.getInstance("PKCS12");
    try (var input = Files.newInputStream(keyStore)) {
      keys.load(input, password.toCharArray());
    }
    var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    keyManagers.init(keys, password.toCharArray());
    var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    trustManagers.init(keys);
    var context = SSLContext.getInstance("TLS");
    context.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);
    return context;
  }

  private static NotificationRepository.Delivery delivery(String channel) {
    return new NotificationRepository.Delivery(
        UUID.randomUUID(),
        channel,
        1,
        "test",
        "review",
        "reports",
        "Expired",
        "Expired",
        "system:grantlapse",
        "2026-12-17T00:00:00Z");
  }
}
