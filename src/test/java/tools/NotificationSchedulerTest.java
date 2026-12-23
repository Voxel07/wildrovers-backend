package tools;

import io.quarkus.mailer.MockMailbox;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import model.User;
import model.notifications.NotificationPreference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class NotificationSchedulerTest {
    @Inject EntityManager em;
    @Inject NotificationService notificationService;
    @Inject NotificationScheduler scheduler;
    @Inject MockMailbox mailbox;

    @BeforeEach
    @Transactional
    void setup() {
        mailbox.clear();
        em.createStatement("DELETE FROM NotificationReceipt").execute();
        em.createStatement("DELETE FROM NotificationItem").execute();
        em.createStatement("DELETE FROM NotificationPreference p WHERE p.user.id IN (970, 971)").execute();
        em.createStatement("DELETE FROM EmailSendLog").execute();
        insertUserIfMissing(970L, "mailSubscriber", "mail-subscriber@test.local");
        insertUserIfMissing(971L, "mailCreator", "mail-creator@test.local");
    }

    @org.junit.jupiter.api.AfterEach
    @Transactional
    void cleanup() {
        em.createStatement("DELETE FROM NotificationReceipt").execute();
        em.createStatement("DELETE FROM NotificationItem").execute();
        em.createStatement("DELETE FROM NotificationPreference p WHERE p.user.id IN (970, 971)").execute();
        em.createNativeStatement("DELETE FROM \"EVENT\" WHERE id IN (998877, 998878)").execute();
    }

    @Test
    @Transactional
    void eventMailRecipientsAreChosenAtTheMorningRun() {
        insertEvent(998877L, "Mail delivery event");
        notificationService.record("EVENT", "CREATED", 998877L, "Mail delivery event", "/events",
                System.currentTimeMillis() + 86_400_000L, true, 971L);
        em.flush();

        // Nothing is decided or sent when the event is created; the morning run is in the future.
        Long fanoutAt = em.createQuery(
                "SELECT i.emailFanoutAt FROM NotificationItem i WHERE i.entityId = 998877", Long.class).getSingleResult();
        assertTrue(fanoutAt > System.currentTimeMillis());
        assertEquals(0L, receiptsOf(970L));

        // Opting in after the event was created still counts: preferences are read at send time.
        subscribe(970L);
        scheduler.deliverEmails();
        em.flush();
        assertEquals(0, mailbox.getMailsSentTo("mail-subscriber@test.local").size());

        makeMorningRunDue();
        scheduler.deliverEmails();
        em.flush();

        assertEquals(1, mailbox.getMailsSentTo("mail-subscriber@test.local").size());
        Long sentAt = em.createQuery(
                "SELECT r.emailLastSentAt FROM NotificationReceipt r WHERE r.user.id = 970",
                Long.class).getSingleResult();
        assertNotNull(sentAt);
        // The log is written in its own transaction; MariaDB hides it from this test's older snapshot.
        assertEquals("SENT", io.quarkus.narayana.jta.QuarkusTransaction.requiringNew().call(() -> em.createQuery(
                "SELECT l.status FROM EmailSendLog l WHERE l.recipient = 'mail-subscriber@test.local'",
                String.class).getSingleResult()));
    }

    @Test
    @Transactional
    void eventCreatedAndDeletedBeforeTheMorningRunSendsNothing() {
        subscribe(970L);
        insertEvent(998878L, "Short-lived event");
        notificationService.record("EVENT", "CREATED", 998878L, "Short-lived event", "/events",
                System.currentTimeMillis() + 86_400_000L, true, 971L);
        em.createNativeStatement("DELETE FROM \"EVENT\" WHERE id = 998878").execute();
        notificationService.record("EVENT", "DELETED", 998878L, "Short-lived event", "/events",
                System.currentTimeMillis() + 86_400_000L, false, 971L);
        em.flush();

        makeMorningRunDue();
        scheduler.deliverEmails();
        scheduler.deliverEmails();
        em.flush();

        assertEquals(0, mailbox.getMailsSentTo("mail-subscriber@test.local").size());
        assertEquals(0L, receiptsOf(970L));
    }

    @Test
    @Transactional
    void digestNewsIsSentOnlyOnceEvenWithoutAcknowledging() {
        subscribe(970L, "FORUM");
        notificationService.record("FORUM", "CREATED", 880001L, "Bollerwagen", "/Forum/Post/880001", null, false, 971L);
        em.flush();
        makeMorningRunDue();
        scheduler.deliverEmails();
        em.flush();

        var mails = mailbox.getMailsSentTo("mail-subscriber@test.local");
        assertEquals(1, mails.size());
        assertTrue(mails.get(0).getHtml().contains("Bollerwagen"));
        assertNotNull(mails.get(0).getText());

        // The next day brings new news; the digest must not repeat yesterday's item.
        notificationService.record("FORUM", "CREATED", 880002L, "Spass in Veckring", "/Forum/Post/880002", null, false, 971L);
        em.flush();
        makeMorningRunDue();
        scheduler.deliverEmails();
        em.flush();

        mails = mailbox.getMailsSentTo("mail-subscriber@test.local");
        assertEquals(2, mails.size());
        assertTrue(mails.get(1).getHtml().contains("Spass in Veckring"));
        assertFalse(mails.get(1).getHtml().contains("Bollerwagen"));

        // A week later, unacknowledged news is not sent again either.
        em.createStatement("UPDATE NotificationReceipt r SET r.emailLastSentAt = :old")
                .setParameter("old", System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000).execute();
        em.clear();
        scheduler.deliverEmails();
        em.flush();
        assertEquals(2, mailbox.getMailsSentTo("mail-subscriber@test.local").size());
    }

    private void subscribe(Long userId) {
        subscribe(userId, "EVENT");
    }

    private void subscribe(Long userId, String resourceType) {
        NotificationPreference preference = new NotificationPreference();
        preference.setUser(em.find(User.class, userId));
        preference.setResourceType(resourceType);
        preference.setEmailEnabled(true);
        preference.setWebhookEnabled(false);
        preference.setUpdatedAt(System.currentTimeMillis());
        em.persist(preference);
        em.flush();
    }

    private void insertEvent(Long id, String title) {
        em.createNativeStatement("DELETE FROM \"EVENT\" WHERE id = :id").setParameter("id", id).execute();
        em.createNativeStatement("INSERT INTO \"EVENT\" (id,title,description,location,event_date,creator_id) "
                + "VALUES (:id,:title,'Desc','Location',TIMESTAMPADD(DAY, 2, CURRENT_TIMESTAMP),971)")
                .setParameter("id", id).setParameter("title", title).execute();
    }

    private void makeMorningRunDue() {
        em.createStatement("UPDATE NotificationItem i SET i.emailFanoutAt = :due WHERE i.emailFanoutAt IS NOT NULL")
                .setParameter("due", System.currentTimeMillis() - 1).execute();
        em.clear();
    }

    private long receiptsOf(Long userId) {
        return em.createQuery("SELECT COUNT(r) FROM NotificationReceipt r WHERE r.user.id = :id", Long.class)
                .setParameter("id", userId).getSingleResult();
    }

    private void insertUserIfMissing(Long id, String username, String email) {
        if (em.find(User.class, id) == null) {
            em.createNativeStatement("INSERT INTO \"USER\" (id,email,userName,password,firstName,lastName,role,isActive,regestrationDate,canCreateCategory,isBlocked) "
                    + "VALUES (:id,:email,:username,'test1234','Mail','Test','Mitglied',true,0,false,false)")
                    .setParameter("id", id)
                    .setParameter("email", email)
                    .setParameter("username", username)
                    .execute();
        }
    }
}
