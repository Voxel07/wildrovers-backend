package tools;

import io.quarkus.runtime.annotations.RegisterForReflection;
import org.hibernate.validator.constraintvalidation.HibernateConstraintValidatorInitializationContext;
import org.hibernate.validator.spi.password.PasswordPolicyBuilder;
import org.hibernate.validator.spi.password.PasswordPolicyDefinition;

/**
 * The one rule for a new account password (signup, reset, change by the board), applied with
 * {@code @PasswordPolicy(AccountPasswordPolicy.class)} or {@link PasswordRules}. The German message of
 * each rule is in {@code ValidationMessages.properties}.
 */
@RegisterForReflection
public class AccountPasswordPolicy implements PasswordPolicyDefinition {
    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 256;

    @Override
    public void configure(PasswordPolicyBuilder policy, HibernateConstraintValidatorInitializationContext context) {
        policy.minLength(MIN_LENGTH).maxLength(MAX_LENGTH);
    }
}
