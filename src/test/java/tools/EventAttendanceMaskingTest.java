package tools;

import model.EventAttendance;
import model.User;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Without a request (so without a known reader) attendees are masked, never shown. */
class EventAttendanceMaskingTest {

    @Test
    void attendeeIsMaskedWhenTheViewerCannotBeDetermined() {
        User user = new User();
        user.setId(42L);
        user.setUserName("someone");
        EventAttendance attendance = new EventAttendance();
        attendance.setUser(user);
        assertEquals("Anonym", attendance.getUserName());
        assertNull(attendance.getUserId());
    }
}
