package helper;

import io.quarkus.hibernate.validator.runtime.jaxrs.ResteasyReactiveViolationException;
import jakarta.validation.ConstraintViolation;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

import java.util.Comparator;

/**
 * A rejected request body answers with the message of one violated constraint, which
 * {@link ErrorResponseFilter} gives the shape of all errors.
 */
@Provider
public class ValidationErrorMapper implements ExceptionMapper<ResteasyReactiveViolationException> {

    static final String GENERIC = "Ungültige Eingabe.";

    @Override
    public Response toResponse(ResteasyReactiveViolationException exception) {
        String message = exception.getConstraintViolations().stream()
                // The violations are a set; sorting makes the same request get the same answer.
                .min(Comparator.<ConstraintViolation<?>, String>comparing(v -> v.getPropertyPath().toString())
                        .thenComparing(ConstraintViolation::getMessage))
                .map(ValidationErrorMapper::germanMessage)
                .orElse(GENERIC);
        return Response.status(Response.Status.BAD_REQUEST).entity(message).build();
    }

    /**
     * A constraint without its own message has the English text of the validator. The password policy is
     * the exception: ValidationMessages.properties has its texts.
     */
    private static String germanMessage(ConstraintViolation<?> violation) {
        String template = violation.getMessageTemplate();
        boolean builtIn = template.startsWith("{jakarta.validation.")
                || (template.startsWith("{org.hibernate.validator.") && !template.contains("PasswordPolicy"));
        return builtIn ? GENERIC : violation.getMessage();
    }
}
