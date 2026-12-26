package model.Users;

/** Body of a password login and of a request for a new verification code: user name or e-mail, and the password. */
public record Credentials(String userName, String email, String password) {

    /** What the account is looked up by: the user name when one was sent, otherwise the e-mail address. */
    public String identifier() {
        return userName != null ? userName : email;
    }
}
