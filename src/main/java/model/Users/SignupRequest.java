package model.Users;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.PasswordPolicy;
import tools.AccountPasswordPolicy;

/**
 * Self-registration payload. Only these fields are accepted from visitors;
 * role, permissions and account status are always set by the server.
 */
public class SignupRequest {

    @NotBlank(message = "Die E-Mail muss gesetzt sein.")
    @Email(message = "Die E-Mail ist ungültig.")
    @Size(max = 254, message = "Die E-Mail darf höchstens 254 Zeichen lang sein.")
    public String email;

    // Length and characters are checked (with the one message for all of them) when the account is created.
    @NotBlank(message = "Der Benutzername muss gesetzt sein.")
    public String userName;

    @NotBlank(message = "Das Passwort muss gesetzt sein.")
    @PasswordPolicy(AccountPasswordPolicy.class)
    public String password;

    @NotBlank(message = "Der Vorname muss gesetzt sein.")
    public String firstName;

    @NotBlank(message = "Der Nachname muss gesetzt sein.")
    public String lastName;
}
