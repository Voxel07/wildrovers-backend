package orm;

import java.util.List;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import io.quarkus.cache.CacheInvalidateAll;
import model.TreasuryEntry;
import model.User;
import model.YearlyFee;

@ApplicationScoped
public class TreasuryOrm {

    @Inject
    EntityManager em;

    /** All bookings, newest first. A team cash box has a few hundred at most. */
    @WithSpan
    public List<TreasuryEntry> list() {
        return em.createQuery("SELECT t FROM TreasuryEntry t ORDER BY t.date DESC, t.id DESC", TreasuryEntry.class)
                .getResultList();
    }

    @WithSpan
    public TreasuryEntry find(Long id) {
        return em.find(TreasuryEntry.class, id);
    }

    /** A member fee paid by a forum member: it is linked to that member's yearly fee. */
    static boolean isMemberFee(TreasuryEntry e) {
        return TreasuryEntry.IN.equals(e.getDirection()) && "MEMBER_FEE".equals(e.getCategory())
                && e.getPartyUserId() != null && e.getFeeYear() != null;
    }

    /**
     * Saves the booking. A member fee also marks the member's yearly fee for its year as paid,
     * unless it already is; the booking remembers whether it set the mark.
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public TreasuryEntry create(TreasuryEntry entry) {
        if (isMemberFee(entry) && !feePaid(entry.getPartyUserId(), entry.getFeeYear())) {
            User member = em.find(User.class, entry.getPartyUserId());
            if (member != null) {
                YearlyFee fee = new YearlyFee(entry.getFeeYear(), member);
                em.persist(fee);
                entry.setFeeMarked(true);
            }
        }
        em.persist(entry);
        return entry;
    }

    /**
     * Deletes the booking. If it marked a yearly fee as paid, the mark passes to another fee
     * booking of the same member and year, or is removed when there is none.
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public boolean delete(Long id) {
        TreasuryEntry entry = em.find(TreasuryEntry.class, id);
        if (entry == null) return false;
        if (entry.isFeeMarked() && isMemberFee(entry)) {
            List<TreasuryEntry> others = em.createQuery(
                    "SELECT t FROM TreasuryEntry t WHERE t.id <> :id AND t.direction = 'IN' "
                            + "AND t.category = 'MEMBER_FEE' AND t.partyUserId = :uid AND t.feeYear = :year "
                            + "ORDER BY t.id", TreasuryEntry.class)
                    .setParameter("id", id)
                    .setParameter("uid", entry.getPartyUserId())
                    .setParameter("year", entry.getFeeYear())
                    .setMaxResults(1)
                    .getResultList();
            if (!others.isEmpty()) {
                others.get(0).setFeeMarked(true);
            } else {
                em.createQuery("DELETE FROM YearlyFee yf WHERE yf.user.id = :uid AND yf.feeYear = :year")
                        .setParameter("uid", entry.getPartyUserId())
                        .setParameter("year", entry.getFeeYear())
                        .executeUpdate();
            }
        }
        em.remove(entry);
        return true;
    }

    @WithSpan
    public boolean feePaid(Long userId, int year) {
        return em.createQuery("SELECT COUNT(yf) FROM YearlyFee yf WHERE yf.user.id = :uid AND yf.feeYear = :year",
                Long.class)
                .setParameter("uid", userId)
                .setParameter("year", year)
                .getSingleResult() > 0;
    }

    /** An account that can be picked as payer or recipient. */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record Member(Long id, String userName, String role) { }

    /** Active accounts, by name. Only id, name and role are loaded. */
    @WithSpan
    public List<Member> activeMembers() {
        return em.createQuery("SELECT u.id, u.userName, u.role FROM User u WHERE u.isActive = true "
                + "ORDER BY LOWER(u.userName)", Object[].class)
                .getResultStream()
                .map(row -> new Member((Long) row[0], (String) row[1], (String) row[2]))
                .toList();
    }

    @WithSpan
    public User findUser(Long id) {
        return em.find(User.class, id);
    }
}
