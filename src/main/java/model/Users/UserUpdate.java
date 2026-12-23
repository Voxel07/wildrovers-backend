package model.Users;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Body of POST /user (board edits an account): only the fields to change. A missing or null field
 * keeps its value, so saving one setting never overwrites another one with an outdated value.
 */
@RegisterForReflection
public class UserUpdate {
    public Long id;
    public String userName;
    public String email;
    public String firstName;
    public String lastName;
    public String role;
    /** New password in plain text. */
    public String password;
    public Boolean isActive;
    /** Older name of {@link #isActive}, still accepted. */
    public Boolean active;
    public Boolean isBlocked;
    /** Fee mark of the current year. */
    public Boolean hasPaidCurrentYear;
    public Boolean canCreateCategory;
}
