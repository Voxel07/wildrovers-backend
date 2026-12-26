package tools;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.quarkus.mailer.MockMailbox;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import model.Event;
import model.User;
import model.notifications.NotificationPreference;
import model.notifications.NotificationReceipt;
import model.notifications.UserWebhook;

/** Who gets which event mail and when; failing receivers, the webhook pause and "mark as read". */
@QuarkusTest
class NotificationDeliveryTest {
    private static final long ANNA = 8900, BEN = 8901, CEM = 8902;
    private static final long DAY = 86_400_000L;

    @Inject EntityManager em;
    @Inject NotificationService notifications;
    @Inject NotificationPreferenceService preferences;
    @Inject NotificationScheduler scheduler;
    @Inject WebhookCrypto crypto;
    @Inject orm.EventOrm eventOrm;
    @Inject MockMailbox mailbox;

    @BeforeEach
    void setup() {
        clear();
        mailbox.clear();
        // No request leaves the test and no host name is resolved.
        QuarkusMock.installMockForType(new WebhookSender() {
            @Override
            public void validateUrl(String url) { }

            @Override
            public int send(String url, String secret, String eventType, String body, String deliveryId) { return 204; }
        }, WebhookSender.class);
        user(ANNA, "ndAnna");
        user(BEN, "ndBen");
        user(CEM, "ndCem");
    }

    @Test
    void aFirstWebhookAddressIsSavedAndItsSecretReturnedOnce() {
        String secret = preferences.save(ANNA, Map.of(), "https://hooks.example/anna");
        assertNotNull(secret);
        assertNull(preferences.save(ANNA, Map.of(), "https://hooks.example/new"));
        UserWebhook saved = preferences.getWebhook(ANNA);
        assertEquals("https://hooks.example/new", crypto.decrypt(saved.getUrlEncrypted()));
        assertTrue(saved.isEnabled());
    }

    /** Titles are user text: whatever they hold, the payload stays valid JSON with the same fields. */
    @Test
    void aWebhookPayloadWithATabInTheTitleIsValidJson() {
        List<String> bodies = new java.util.ArrayList<>();
        QuarkusMock.installMockForType(new WebhookSender() {
            @Override
            public void validateUrl(String url) { }

            @Override
            public int send(String url, String secret, String eventType, String body, String deliveryId) {
                bodies.add(body);
                return 204;
            }
        }, WebhookSender.class);
        preferences.save(ANNA, Map.of("FORUM", new NotificationPreferenceService.ChannelSelection(false, true)),
                "https://hooks.example/anna");
        String title = "a\tb \"c\" \\ d\ne";
        notifications.record("FORUM", "CREATED", 1L, title, null, null, false, BEN);

        scheduler.deliverWebhooks();

        assertEquals(1, bodies.size());
        try (var json = jakarta.json.Json.createReader(new java.io.StringReader(bodies.getFirst()))) {
            var payload = json.readObject();
            assertEquals("notification.immediate", payload.getString("type"));
            var item = payload.getJsonArray("notifications").getJsonObject(0);
            assertEquals(title, item.getString("title"));
            assertEquals("FORUM", item.getString("resource"));
            assertEquals("CREATED", item.getString("action"));
            assertEquals(1, item.getInt("entityId"));
            assertTrue(item.isNull("url"));
        }
    }

    @AfterEach
    void clear() {
        tx(() -> {
            for (String statement : new String[] {
                    "DELETE FROM NOTIFICATION_RECEIPT", "DELETE FROM NOTIFICATION_ITEM", "DELETE FROM EMAIL_SEND_LOG",
                    "DELETE FROM NOTIFICATION_PREFERENCE WHERE user_id BETWEEN 8900 AND 8999",
                    "DELETE FROM USER_WEBHOOK WHERE user_id BETWEEN 8900 AND 8999",
                    "DELETE FROM EVENT_ATTENDANCES WHERE user_id BETWEEN 8900 AND 8999",
                    "DELETE FROM EVENT WHERE title LIKE 'Nd%'",
                    "DELETE FROM \"USER\" WHERE id BETWEEN 8900 AND 8999" }) {
                em.createNativeStatement(statement).execute();
            }
        });
    }

    private void tx(Runnable work) {
        QuarkusTransaction.requiringNew().run(work);
    }

    private void user(long id, String name) {
        tx(() -> em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) VALUES ("
                + id + ",'" + name + "@t.l','" + name + "','Nd','Test','Mitglied',true,0,false,false)").execute());
    }

    private void subscribe(long userId, String type, boolean email, boolean webhook) {
        tx(() -> {
            NotificationPreference preference = new NotificationPreference();
            preference.setUser(em.find(User.class, userId));
            preference.setResourceType(type);
            preference.setEmailEnabled(email);
            preference.setWebhookEnabled(webhook);
            preference.setUpdatedAt(0L);
            em.persist(preference);
        });
    }

    private long event(LocalDateTime date) {
        return QuarkusTransaction.requiringNew().call(() -> {
            Event event = new Event();
            event.setTitle("Nd Grillen");
            event.setLocation("Lager");
            event.setEventDate(date);
            event.setCreator(em.find(User.class, ANNA));
            em.persist(event);
            return event.getId();
        });
    }

    private void announce(long eventId, String action) {
        tx(() -> notifications.recordEvent(em.find(Event.class, eventId), action, ANNA, "https://wr.example"));
    }

    private void moveTo(long eventId, LocalDateTime date) {
        tx(() -> em.find(Event.class, eventId).setEventDate(date));
        announce(eventId, "UPDATED");
    }

    /** What POST /event/{id}/attendance does. */
    private void answer(long eventId, long userId) {
        eventOrm.saveAttendance(eventId, userId, "YES");
        notifications.acknowledgeEvent(userId, eventId);
    }

    private void morningRun() {
        tx(() -> em.createStatement("UPDATE NotificationItem i SET i.emailFanoutAt = 1 WHERE i.emailFanoutAt IS NOT NULL").execute());
        for (int i = 0; i < 6; i++) scheduler.deliverEmails();
    }

    private void aWeekLater() {
        tx(() -> em.createStatement("UPDATE NotificationReceipt r SET r.emailLastSentAt = r.emailLastSentAt - :week WHERE r.emailLastSentAt IS NOT NULL")
                .setParameter("week", 7 * DAY + 1).execute());
        for (int i = 0; i < 6; i++) scheduler.deliverEmails();
    }

    private List<io.quarkus.mailer.Mail> mails(String name) {
        return mailbox.getMailsSentTo(name + "@t.l");
    }

    private List<NotificationReceipt> receipts(long userId) {
        return QuarkusTransaction.requiringNew().call(() -> em.createQuery(
                "SELECT r FROM NotificationReceipt r WHERE r.user.id = :id ORDER BY r.id", NotificationReceipt.class)
                .setParameter("id", userId).getResultList());
    }

    private static String day(LocalDateTime date) {
        return date.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"));
    }

    // ── Event mails ──

    @Test
    void aNewEventIsMailedWithItsCurrentDate() {
        subscribe(BEN, "EVENT", true, false);
        LocalDateTime wrong = LocalDateTime.now().plusDays(20), right = LocalDateTime.now().plusDays(25);
        long event = event(wrong);
        announce(event, "CREATED");
        moveTo(event, right);
        morningRun();
        assertEquals(1, mails("ndBen").size(), "one mail for creation and correction together");
        assertTrue(mails("ndBen").getFirst().getText().contains(day(right)));
        assertFalse(mails("ndBen").getFirst().getText().contains(day(wrong)));
    }

    @Test
    void aMailHeldBackIsSentWithTheDateOfThatMoment() {
        subscribe(BEN, "EVENT", false, true);
        long event = event(LocalDateTime.now().plusDays(20));
        announce(event, "CREATED");
        LocalDateTime later = LocalDateTime.now().plusDays(22);
        tx(() -> em.find(Event.class, event).setEventDate(later));
        Long start = notifications.dueEventBatches(NotificationService.Channel.WEBHOOK).getFirst().items().getFirst().eventStartAt();
        assertEquals(later.toLocalDate(), java.time.Instant.ofEpochMilli(start)
                .atZone(java.time.ZoneId.of("Europe/Berlin")).toLocalDate());
    }

    @Test
    void noRequestToAnswerAfterACancellation() {
        subscribe(BEN, "EVENT", true, false);
        long event = event(LocalDateTime.now().plusDays(30));
        announce(event, "CREATED");
        morningRun();
        aWeekLater();
        assertEquals(2, mails("ndBen").size(), "the weekly request while the event stands");
        announce(event, "DELETED");
        eventOrm.deleteEvent(event);
        morningRun();
        assertEquals(3, mails("ndBen").size());
        assertTrue(mails("ndBen").getLast().getSubject().contains("abgesagt"));
        aWeekLater();
        assertEquals(3, mails("ndBen").size());
    }

    @Test
    void anEditedEventKeepsOneWeeklySeries() {
        subscribe(BEN, "EVENT", true, false);
        long event = event(LocalDateTime.now().plusDays(30));
        announce(event, "CREATED");
        morningRun();
        moveTo(event, LocalDateTime.now().plusDays(31));
        morningRun();
        assertEquals(2, mails("ndBen").size());
        aWeekLater();
        assertEquals(3, mails("ndBen").size());
    }

    @Test
    void noMailForAnEventThatIsOver() {
        subscribe(BEN, "EVENT", true, false);
        long event = event(LocalDateTime.now().minusDays(3));
        announce(event, "UPDATED");
        morningRun();
        assertEquals(0, mails("ndBen").size());
    }

    @Test
    void whoAnsweredHearsAboutChangesButIsNotAskedAgain() {
        subscribe(BEN, "EVENT", true, false);
        subscribe(CEM, "EVENT", true, false);
        long event = event(LocalDateTime.now().plusDays(30));
        announce(event, "CREATED");
        answer(event, BEN);
        LocalDateTime moved = LocalDateTime.now().plusDays(33);
        moveTo(event, moved);
        morningRun();

        assertEquals(1, mails("ndBen").size());
        String text = mails("ndBen").getFirst().getText();
        assertTrue(text.contains("Event geändert") && text.contains(day(moved)) && text.contains("ob deine Antwort noch passt"), text);
        assertEquals(1, mails("ndCem").size());
        assertTrue(mails("ndCem").getFirst().getText().contains("Neues Event"));
        aWeekLater();
        assertEquals(1, mails("ndBen").size());
        assertEquals(2, mails("ndCem").size());
    }

    @Test
    void anAnswerCoversTheChangesBeforeIt() {
        subscribe(BEN, "EVENT", true, false);
        long event = event(LocalDateTime.now().plusDays(30));
        announce(event, "CREATED");
        moveTo(event, LocalDateTime.now().plusDays(33));
        answer(event, BEN);
        answer(event, BEN);
        morningRun();
        assertEquals(0, mails("ndBen").size());
    }

    // ── Failing receivers ──

    @Test
    void anAddressThatFailsDoesNotHoldUpTheOthers() {
        subscribe(BEN, "EVENT", true, false);
        subscribe(CEM, "EVENT", true, false);
        tx(() -> em.createNativeStatement("UPDATE \"USER\" SET email = '' WHERE id = " + BEN).execute());
        long event = event(LocalDateTime.now().plusDays(30));
        announce(event, "CREATED");
        tx(() -> em.createStatement("UPDATE NotificationItem i SET i.emailFanoutAt = 1").execute());
        scheduler.deliverEmails();
        assertEquals(1, mails("ndCem").size(), "sent in the same run");

        NotificationReceipt failed = receipts(BEN).getFirst();
        assertEquals(1, failed.getEmailAttempts());
        long firstWait = failed.getEmailNextAttemptAt() - System.currentTimeMillis();
        long previous = firstWait;
        for (int attempt = 2; attempt <= NotificationService.MAX_EMAIL_ATTEMPTS; attempt++) {
            assertTrue(receipts(BEN).getFirst().isEmailRequested());
            tx(() -> em.createStatement("UPDATE NotificationReceipt r SET r.emailNextAttemptAt = 1 WHERE r.user.id = " + BEN).execute());
            scheduler.deliverEmails();
            assertEquals(attempt, receipts(BEN).getFirst().getEmailAttempts());
            long wait = receipts(BEN).getFirst().getEmailNextAttemptAt() - System.currentTimeMillis();
            assertTrue(wait >= previous - 5000, "the wait never gets shorter");
            previous = wait;
        }
        assertTrue(previous > 10 * firstWait);
        assertFalse(receipts(BEN).getFirst().isEmailRequested(), "given up");
    }

    @Test
    void waitingForTheMailQuotaIsNoFailedAttempt() {
        subscribe(BEN, "FORUM", true, false);
        tx(() -> {
            for (int i = 0; i < 12; i++) {
                em.createNativeStatement("INSERT INTO EMAIL_SEND_LOG (recipient,mail_type,status,created_at) VALUES ('ndben@t.l','NOTIFICATION','SENT',"
                        + (System.currentTimeMillis() - 2 * 3_600_000L) + ")").execute();
            }
        });
        notifications.record("FORUM", "CREATED", 1L, "Nd Post", "/x", null, false, ANNA);
        morningRun();
        NotificationReceipt waiting = receipts(BEN).getFirst();
        assertEquals(0, waiting.getEmailAttempts());
        assertTrue(waiting.isEmailRequested());
        assertTrue(waiting.getEmailNextAttemptAt() > System.currentTimeMillis());
    }

    @Test
    void switchedOffChannelsLeaveTheQueue() {
        subscribe(BEN, "EVENT", false, true);
        announce(event(LocalDateTime.now().plusDays(30)), "CREATED");
        tx(() -> em.createStatement("UPDATE NotificationPreference p SET p.webhookEnabled = false WHERE p.user.id = " + BEN).execute());
        assertTrue(notifications.dueEventBatches(NotificationService.Channel.WEBHOOK).isEmpty());
        assertFalse(receipts(BEN).getFirst().isWebhookRequested());
    }

    // ── Webhook pause ──

    private void webhook(long userId, String url) {
        tx(() -> {
            UserWebhook webhook = new UserWebhook();
            webhook.setUser(em.find(User.class, userId));
            webhook.setUrlEncrypted(crypto.encrypt(url));
            webhook.setSecretEncrypted(crypto.encrypt("secret"));
            webhook.setEnabled(true);
            em.persist(webhook);
        });
    }

    /** Ben's webhook failed six times and pauses; one event waits for it. */
    private void pausedWebhook() {
        subscribe(BEN, "EVENT", false, true);
        webhook(BEN, "https://alt.example/x");
        Long id = preferences.getWebhook(BEN).getId();
        for (int i = 0; i < 6; i++) preferences.recordWebhookResult(id, false, "HTTP 500");
        announce(event(LocalDateTime.now().plusDays(30)), "CREATED");
        scheduler.deliverWebhooks();
        em.clear(); // the webhook read above
        assertNull(preferences.target(BEN));
        assertTrue(notifications.dueEventBatches(NotificationService.Channel.WEBHOOK).isEmpty(), "waits outside the queue");
        assertTrue(receipts(BEN).getFirst().isWebhookRequested());
        assertEquals(0, receipts(BEN).getFirst().getWebhookAttempts());
    }

    @Test
    void aCorrectedWebhookAddressEndsThePause() {
        pausedWebhook();
        preferences.save(BEN, Map.of(), "https://neu.example/x");
        em.clear();
        assertEquals("https://neu.example/x", preferences.target(BEN).url());
        assertEquals(1, notifications.dueEventBatches(NotificationService.Channel.WEBHOOK).size(), "the waiting event is due at once");
        assertTrue(preferences.getPreferences(BEN).stream().anyMatch(p -> "EVENT".equals(p.getResourceType()) && p.isWebhookEnabled()),
                "types left out of a request keep their setting");
    }

    @Test
    @TestSecurity(user = "ndBen", roles = "Mitglied")
    void aSuccessfulTestEndsThePause() {
        pausedWebhook();
        given().post("/user/me/notifications/webhook/test").then().statusCode(200);
        em.clear();
        assertNotNull(preferences.target(BEN));
        assertEquals(1, notifications.dueEventBatches(NotificationService.Channel.WEBHOOK).size());
    }

    // ── Mark as read ──

    @Test
    @TestSecurity(user = "ndBen", roles = "Mitglied")
    void newsMarkedAsReadIsNotInTheNextMail() {
        subscribe(BEN, "FORUM", true, false);
        notifications.record("FORUM", "CREATED", 1L, "Nd gelesen", "/x", null, false, ANNA);
        notifications.record("FORUM", "CREATED", 2L, "Nd nur Vorstand", "/x", null, false, ANNA, "Vorstand");
        given().contentType(ContentType.JSON).post("/user/me/notifications/acknowledge").then().statusCode(200)
                .body("acknowledged", org.hamcrest.Matchers.is(1));
        given().contentType(ContentType.JSON).post("/user/me/notifications/acknowledge").then().statusCode(200)
                .body("acknowledged", org.hamcrest.Matchers.is(0));
        notifications.record("FORUM", "CREATED", 3L, "Nd neu", "/x", null, false, ANNA);
        morningRun();
        assertEquals(1, mails("ndBen").size());
        String text = mails("ndBen").getFirst().getText();
        assertTrue(text.contains("Nd neu"));
        assertFalse(text.contains("Nd gelesen"));
    }
}
