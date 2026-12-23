package tools;
import java.time.LocalDate;
import java.time.ZoneId;

public final class Time {

    /** The club's time zone. The server runs in UTC, where the day changes one or two hours later. */
    public static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

    /** Today for the club: use this instead of {@code LocalDate.now()}. */
    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    public Time(){
    }

    public static long currentTimeInMillis() {
        return System.currentTimeMillis();
    }
}
