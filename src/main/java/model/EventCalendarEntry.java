package model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.Length;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.UUID;

/** Calendar link and durable retry state. Rows awaiting deletion can outlive their event. */
@Entity
@Table(name = "EVENT_CALENDAR_ENTRY")
public class EventCalendarEntry {
    @Id
    @Column(name = "event_id")
    private Long eventId;

    @Column(name = "request_key", length = 36, nullable = false)
    private String requestKey;

    @Column(name = "calendar_id", length = 36, nullable = false)
    @org.hibernate.annotations.ColumnDefault("'shared'")
    private String calendarId;

    @JdbcTypeCode(SqlTypes.LONG32VARCHAR)
    @Column(name = "create_payload", length = Length.LONG32)
    private String createPayload;

    @Column(name = "calendar_event_id", length = 36)
    private String calendarEventId;

    @Column(nullable = false)
    private boolean deleted;

    protected EventCalendarEntry() {
    }

    public EventCalendarEntry(Long eventId, String calendarId, String createPayload) {
        this.eventId = eventId;
        this.calendarId = calendarId;
        this.requestKey = UUID.randomUUID().toString();
        this.createPayload = createPayload;
    }

    public Long getEventId() {
        return eventId;
    }

    public String getRequestKey() {
        return requestKey;
    }

    public String getCalendarId() {
        return calendarId;
    }

    public String getCreatePayload() {
        return createPayload;
    }

    public String getCalendarEventId() {
        return calendarEventId;
    }

    public void link(String calendarEventId) {
        this.calendarEventId = calendarEventId;
        this.createPayload = null;
    }

    public boolean isDeleted() {
        return deleted;
    }

    public void markDeleted() {
        deleted = true;
    }
}
