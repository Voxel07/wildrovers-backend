package tools;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebhookSenderTest {

    private static WebhookSender sender(boolean requireHttps) {
        WebhookSender sender = new WebhookSender();
        sender.requireHttps = requireHttps;
        sender.timeoutSeconds = 30;
        sender.deadlineSeconds = 15;
        return sender;
    }

    @Test
    void privateAndUnresolvableTargetsAreRejectedWithOneGenericMessage() {
        WebhookSender sender = sender(false);
        for (String url : new String[] { "http://127.0.0.1/hook", "http://10.1.2.3/hook", "https://169.254.169.254/latest",
                "http://[::1]/x", "https://no-such-host.invalid/hook" }) {
            WebhookSender.UrlRejectedException e = assertThrows(WebhookSender.UrlRejectedException.class,
                    () -> sender.resolveTarget(url), url);
            assertEquals("Die Webhook-URL ist nicht erreichbar oder nicht erlaubt.", e.getMessage());
            assertFalse(e.getMessage().contains("127.0.0.1") || e.getMessage().contains("invalid"));
        }
    }

    @Test
    void syntaxAndSchemeErrorsKeepTheirOwnMessages() {
        WebhookSender sender = sender(true);
        assertEquals("Webhook-URLs müssen HTTPS verwenden",
                assertThrows(IllegalArgumentException.class, () -> sender.resolveTarget("http://example.com/")).getMessage());
        assertEquals("Ungültige Webhook-URL",
                assertThrows(IllegalArgumentException.class, () -> sender.resolveTarget("http://exa mple.com/")).getMessage());
    }

    @Test
    void aReceiverThatNeverAnswersIsCutOffAtTheDeadline() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            WebhookSender sender = sender(false);
            sender.timeoutSeconds = 60;   // the per-read timeout alone would wait a minute
            sender.deadlineSeconds = 1;
            WebhookSender.Target target = new WebhookSender.Target(URI.create("http://localhost/hook"),
                    InetAddress.getLoopbackAddress(), server.getLocalPort(), false);
            long started = System.nanoTime();
            assertThrows(java.io.IOException.class, () -> sender.deliver(target, "secret", "test", "{}", "id"));
            long seconds = (System.nanoTime() - started) / 1_000_000_000L;
            assertTrue(seconds < 10, "took " + seconds + "s");
        }
    }
}
