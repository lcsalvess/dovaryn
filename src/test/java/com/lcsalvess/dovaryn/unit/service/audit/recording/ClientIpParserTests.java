package com.lcsalvess.dovaryn.unit.service.audit.recording;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.lcsalvess.dovaryn.service.audit.recording.ClientIpParser;
import com.lcsalvess.dovaryn.support.logging.LogCaptureExtension;
import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Client IP parser")
class ClientIpParserTests {

  @RegisterExtension
  private final LogCaptureExtension logs =
      LogCaptureExtension.forClasses(ClientIpParser.class)
          .withLevel(Level.DEBUG);

  @Nested
  @DisplayName("IPv4 parsing")
  class Ipv4ParsingTests {

    @Test
    @DisplayName("Should parse an IPv4 literal into an InetAddress")
    void shouldParseIpv4Address() {
      InetAddress result = ClientIpParser.parse("192.0.2.10");

      assertNotNull(result);
      assertArrayEquals(
          new byte[] {
              (byte) 192,
              0,
              2,
              10
          },
          result.getAddress()
      );
    }

    @Test
    @DisplayName("Should reject an IPv4 address with an out-of-range octet")
    void shouldRejectIpv4AddressWithOutOfRangeOctet() {
      assertNull(ClientIpParser.parse("999.999.999.999"));
    }
  }

  @Nested
  @DisplayName("IPv6 parsing")
  class Ipv6ParsingTests {

    @Test
    @DisplayName("Should parse an IPv6 literal into an InetAddress")
    void shouldParseIpv6Address() {
      InetAddress result = ClientIpParser.parse("2001:db8::1");

      assertNotNull(result);
      assertArrayEquals(
          new byte[] {
              (byte) 0x20,
              (byte) 0x01,
              (byte) 0x0d,
              (byte) 0xb8,
              0, 0, 0, 0,
              0, 0, 0, 0,
              0, 0, 0, 1
          },
          result.getAddress()
      );
    }

    @Test
    @DisplayName(
        "Should discard malformed IPv6 addresses without exposing parsing exceptions"
    )
    void shouldDiscardMalformedIpv6Address() {
      InetAddress result = ClientIpParser.parse("::::");

      assertNull(result);

      List<ILoggingEvent> debugEvents = debugEvents();

      assertEquals(1, debugEvents.size());

      ILoggingEvent debugEvent = debugEvents.getFirst();

      assertEquals(
          "Ignoring invalid IP address in audit event",
          debugEvent.getFormattedMessage()
      );

      assertNull(
          debugEvent.getThrowableProxy(),
          "The log event should not contain the original parsing exception."
      );
    }

    @Test
    @DisplayName("Should discard IPv6 candidates containing invalid characters")
    void shouldDiscardIpv6CandidateContainingInvalidCharacters() {
      InetAddress result = ClientIpParser.parse("2001:db8::g");

      assertNull(result);

      List<ILoggingEvent> debugEvents = debugEvents();

      assertEquals(1, debugEvents.size());
      assertEquals(
          "Ignoring non-literal IP address in audit event",
          debugEvents.getFirst().getFormattedMessage()
      );
    }
  }

  @Nested
  @DisplayName("Invalid and missing addresses")
  class InvalidAddressTests {

    @ParameterizedTest(name = "[{index}] Should reject \"{0}\"")
    @ValueSource(strings = {
        "1.2.3.4, 5.6.7.8",
        "<script>",
        "a b",
        "1234567890123456789012345678901234567890123456",
        "192.0.2.10/24",
        "localhost",
        "example.com",
        ""
    })
    @DisplayName("Should discard invalid or non-literal IP addresses")
    void shouldDiscardInvalidIpAddress(String clientIp) {
      assertNull(ClientIpParser.parse(clientIp));
    }

    @Test
    @DisplayName("Should preserve a missing IP address")
    void shouldPreserveNullIpAddress() {
      assertNull(ClientIpParser.parse(null));
    }

    @Test
    @DisplayName("Should discard a blank IP address")
    void shouldDiscardBlankIpAddress() {
      assertNull(ClientIpParser.parse("   "));
    }
  }

  private List<ILoggingEvent> debugEvents() {
    return logs.events(Level.DEBUG);
  }
}
