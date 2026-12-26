package orm;

import java.util.List;

import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import io.quarkus.cache.CacheInvalidateAll;
import model.TreasuryEntry;
import model.TreasuryReceipt;
import model.User;
import model.YearlyFee;

@ApplicationScoped
public class TreasuryOrm {

    @Inject
    EntityManager em;

    /**
     * All bookings, newest first, each with its receipts. A team cash box has a few hundred at
     * most; the receipts of all of them are read in one query.
     */
    @WithSpan
    public List<TreasuryEntry> list() {
        List<TreasuryEntry> entries = em.createQuery(
                "SELECT t FROM TreasuryEntry t ORDER BY t.date DESC, t.id DESC", TreasuryEntry.class)
                .getResultList();
        java.util.Map<Long, List<TreasuryReceipt.Info>> receipts = new java.util.HashMap<>();
        em.createQuery("SELECT r FROM TreasuryReceipt r ORDER BY r.id", TreasuryReceipt.class)
                .getResultStream()
                .forEach(r -> receipts.computeIfAbsent(r.getEntry().getId(), _ -> new java.util.ArrayList<>())
                        .add(r.info()));
        entries.forEach(e -> e.setReceipts(receipts.getOrDefault(e.getId(), List.of())));
        return entries;
    }

    /**
     * Balance per account, summed by the database ({@code SUM ... GROUP BY account}) instead of
     * adding up every booking in memory. Money in and transfers received add, money out and
     * transfers sent subtract. {@code accounts} come first (with 0 when unused), as in the ledger.
     */
    @WithSpan
    public java.util.Map<String, java.math.BigDecimal> balances(java.util.Collection<String> accounts) {
        java.util.Map<String, java.math.BigDecimal> balances = new java.util.LinkedHashMap<>();
        accounts.forEach(a -> balances.put(a, java.math.BigDecimal.ZERO));
        List<Object[]> sums = em.createQuery(
                "SELECT t.account, t.direction, SUM(t.amount) FROM TreasuryEntry t GROUP BY t.account, t.direction",
                Object[].class).getResultList();
        for (Object[] row : sums) {
            String account = (String) row[0];
            java.math.BigDecimal sum = (java.math.BigDecimal) row[2];
            switch ((String) row[1]) {
                case TreasuryEntry.IN -> balances.merge(account, sum, java.math.BigDecimal::add);
                case TreasuryEntry.OUT, TreasuryEntry.TRANSFER -> balances.merge(account, sum.negate(), java.math.BigDecimal::add);
                default -> { }
            }
        }
        List<Object[]> received = em.createQuery(
                "SELECT t.toAccount, SUM(t.amount) FROM TreasuryEntry t WHERE t.direction = :transfer GROUP BY t.toAccount",
                Object[].class).setParameter("transfer", TreasuryEntry.TRANSFER).getResultList();
        for (Object[] row : received) {
            balances.merge((String) row[0], (java.math.BigDecimal) row[1], java.math.BigDecimal::add);
        }
        return balances;
    }

    @WithSpan
    public TreasuryReceipt findReceipt(Long id) {
        return em.find(TreasuryReceipt.class, id);
    }

    @WithSpan
    public long receiptCount(Long entryId) {
        return em.createQuery("SELECT COUNT(r) FROM TreasuryReceipt r WHERE r.entry.id = :id", Long.class)
                .setParameter("id", entryId)
                .getSingleResult();
    }

    /**
     * Saves a receipt of the booking, unless the booking is gone or already has {@code max}
     * receipts. The booking row is locked so that parallel uploads cannot pass the limit.
     *
     * @return the saved receipt, or null when the booking does not exist
     * @throws IllegalStateException when the booking already has {@code max} receipts
     */
    @Transactional
    @WithSpan
    public TreasuryReceipt addReceipt(Long entryId, TreasuryReceipt receipt, int max) {
        TreasuryEntry entry = em.find(TreasuryEntry.class, entryId, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (entry == null) return null;
        if (receiptCount(entryId) >= max) {
            throw new IllegalStateException("too many receipts");
        }
        receipt.setEntry(entry);
        em.persist(receipt);
        return receipt;
    }

    /** Deletes the receipt row; the caller removes the file. */
    @Transactional
    @WithSpan
    public boolean deleteReceipt(Long id) {
        TreasuryReceipt receipt = em.find(TreasuryReceipt.class, id);
        if (receipt == null) return false;
        em.remove(receipt);
        return true;
    }

    /** Stored file names of the booking's receipts. */
    @WithSpan
    public List<String> receiptFiles(Long entryId) {
        return em.createQuery("SELECT r.fileName FROM TreasuryReceipt r WHERE r.entry.id = :id", String.class)
                .setParameter("id", entryId)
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
        if (isMemberFee(entry)) {
            markFee(entry, entry.getRecordedByName());
        }
        em.persist(entry);
        return entry;
    }

    /**
     * Changes the booking to the values of {@code changes}; who entered it and its receipts stay.
     * When a member fee changes its member or year, or stops being a member fee, the paid mark it
     * set is released (see {@link #delete}) and the new member's fee for the new year is marked.
     *
     * @return the changed booking, or null when it does not exist
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public TreasuryEntry update(Long id, TreasuryEntry changes, String editorName) {
        TreasuryEntry entry = em.find(TreasuryEntry.class, id, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (entry == null) return null;
        boolean sameFee = isMemberFee(entry) && isMemberFee(changes)
                && entry.getPartyUserId().equals(changes.getPartyUserId())
                && entry.getFeeYear().equals(changes.getFeeYear());
        if (!sameFee) {
            if (entry.isFeeMarked() && isMemberFee(entry)) {
                releaseFeeMark(entry);
            }
            entry.setFeeMarked(false);
        }
        entry.setDirection(changes.getDirection());
        entry.setAccount(changes.getAccount());
        entry.setToAccount(changes.getToAccount());
        entry.setAmount(changes.getAmount());
        entry.setDate(changes.getDate());
        entry.setCategory(changes.getCategory());
        entry.setFeeYear(changes.getFeeYear());
        entry.setDescription(changes.getDescription());
        entry.setPartyUserId(changes.getPartyUserId());
        entry.setPartyName(changes.getPartyName());
        entry.setDirectPayment(changes.isDirectPayment());
        entry.setUpdatedAt(System.currentTimeMillis());
        entry.setUpdatedByName(editorName);
        if (!sameFee && isMemberFee(entry)) {
            markFee(entry, editorName);
        }
        return entry;
    }

    /**
     * Marks the member's yearly fee for the booking's year as paid, unless it already is; the
     * booking remembers whether it set the mark. The member row is locked like in fee approval,
     * so the same fee is never marked twice.
     */
    private void markFee(TreasuryEntry entry, String markedByName) {
        User member = em.find(User.class, entry.getPartyUserId(), jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (member == null || feePaid(member.getId(), entry.getFeeYear())) return;
        YearlyFee fee = new YearlyFee(entry.getFeeYear(), member);
        fee.setMarkedAt(System.currentTimeMillis());
        fee.setMarkedByName(markedByName);
        em.persist(fee);
        entry.setFeeMarked(true);
    }

    /**
     * The booking no longer stands for the yearly fee it marked as paid: the mark passes to
     * another fee booking of the same member and year, or is removed when there is none.
     */
    private void releaseFeeMark(TreasuryEntry entry) {
        List<TreasuryEntry> others = em.createQuery(
                "SELECT t FROM TreasuryEntry t WHERE t.id <> :id AND t.direction = 'IN' "
                        + "AND t.category = 'MEMBER_FEE' AND t.partyUserId = :uid AND t.feeYear = :year "
                        + "ORDER BY t.id", TreasuryEntry.class)
                .setParameter("id", entry.getId())
                .setParameter("uid", entry.getPartyUserId())
                .setParameter("year", entry.getFeeYear())
                .setMaxResults(1)
                .getResultList();
        if (!others.isEmpty()) {
            others.getFirst().setFeeMarked(true);
        } else {
            em.createStatement("DELETE FROM YearlyFee yf WHERE yf.user.id = :uid AND yf.feeYear = :year")
                    .setParameter("uid", entry.getPartyUserId())
                    .setParameter("year", entry.getFeeYear())
                    .execute();
        }
    }

    /**
     * Deletes the booking. If it marked a yearly fee as paid, the mark passes to another fee
     * booking of the same member and year, or is removed when there is none.
     */
    @Transactional
    @CacheInvalidateAll(cacheName = "team-members")
    @WithSpan
    public boolean delete(Long id) {
        // Locked like in update, so the fee mark released here is the one the booking has now.
        TreasuryEntry entry = em.find(TreasuryEntry.class, id, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (entry == null) return false;
        if (entry.isFeeMarked() && isMemberFee(entry)) {
            releaseFeeMark(entry);
        }
        em.createStatement("DELETE FROM TreasuryReceipt r WHERE r.entry.id = :id")
                .setParameter("id", id)
                .execute();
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

    /** Whether the Teamkasse holds a member fee booking of this member for {@code year}. */
    @WithSpan
    public boolean feeBooked(Long userId, int year) {
        return em.createQuery("SELECT COUNT(t) FROM TreasuryEntry t WHERE t.direction = 'IN' "
                        + "AND t.category = 'MEMBER_FEE' AND t.partyUserId = :uid AND t.feeYear = :year", Long.class)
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
