package tools;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.hibernate.validator.constraints.PasswordPolicy;

/** Checks a plain-text password against {@link AccountPasswordPolicy} where no request DTO carries the constraint. */
@ApplicationScoped
public class PasswordRules {

    record Candidate(@PasswordPolicy(AccountPasswordPolicy.class) String password) { }

    @Inject
    Validator validator;

    /** The message to show, or null when {@code password} meets the policy. */
    public String violation(String password) {
        if (password == null) return "Das Passwort muss gesetzt sein.";
        return validator.validate(new Candidate(password)).stream()
                .map(ConstraintViolation::getMessage)
                .findFirst().orElse(null);
    }
}
