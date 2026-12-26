package resources;

import tools.jackson.databind.node.JsonNodeFactory;

//Quarkus zeug
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

//Logging zeug

//HTTP Requests
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;

import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.annotation.security.PermitAll;

//Eigene Imports
import orm.Secrets.SecretOrm;

@Path("/secrets")
@ApplicationScoped
public class SecretRecource {

    @Inject SecretOrm secretOrm;
    @Inject jakarta.persistence.EntityManager em;
    @Inject tools.AsyncMail asyncMail;
    @Inject helper.AccountSnapshotCache accountSnapshots;
    @Inject orm.AuthSessionOrm authSessions;
    @Inject tools.PasswordRules passwordRules;

    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "app.password-reset.ttl", defaultValue = "30m")
    java.time.Duration resetTokenTtl;

    private static Response success(String message) {
        return Response.ok(JsonNodeFactory.instance.objectNode()
                .put("status", "success").put("message", message)).build();
    }

    /** A plain message; helper.ErrorResponseFilter gives it the shape of all errors. */
    private static Response error(Response.Status status, String message) {
        return Response.status(status).entity(message).build();
    }

    public static class VerificationRequest {
        public String email;
        public String code;
    }

    @POST
    @Path("/verify")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response verifyUser(VerificationRequest request){

        if (request == null || request.email == null || request.code == null) {
            return error(Response.Status.BAD_REQUEST, "E-Mail und Code müssen ausgefüllt sein");
        }

        String result = secretOrm.verifyUser(request.email, request.code);
        if (SecretOrm.VERIFIED.equals(result)) {
            return success(SecretOrm.VERIFIED);
        }
        return error(Response.Status.BAD_REQUEST, result);
    }

    public static class ResetRequest {
        public String email;
    }

    public static class ResetPasswordRequest {
        public String token;
        public String password;
    }

    @POST
    @Path("/reset-request")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response requestPasswordReset(ResetRequest request) {
        if (request == null || request.email == null || request.email.isBlank()) {
            return error(Response.Status.BAD_REQUEST, "E-Mail-Adresse muss ausgefüllt sein");
        }

        // The token is committed before the mail is queued; the mail goes out on a worker thread.
        String recipient = request.email.trim();
        String token = secretOrm.createResetToken(recipient);
        if (token != null) {
            asyncMail.passwordReset(recipient, token);
        }

        // Always return success to prevent email guessing
        return success(
                "Falls diese E-Mail-Adresse registriert ist, wurde ein Link zum Zurücksetzen des Passworts gesendet.");
    }

    @POST
    @Path("/reset-password")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    @jakarta.transaction.Transactional(jakarta.transaction.Transactional.TxType.NOT_SUPPORTED)
    public Response resetPassword(ResetPasswordRequest request) {
        if (request == null || request.token == null || request.token.isBlank() || request.password == null) {
            return error(Response.Status.BAD_REQUEST, "Token und neues Passwort müssen ausgefüllt sein");
        }

        String invalid = passwordRules.violation(request.password);
        if (invalid != null) {
            return error(Response.Status.BAD_REQUEST, invalid);
        }

        String passwordHash = tools.PasswordHasher.hash(request.password);
        return applyResetPassword(request, passwordHash);
    }

    @jakarta.transaction.Transactional
    Response applyResetPassword(ResetPasswordRequest request, String passwordHash) {
        model.Users.Secret secret = secretOrm.findByResetToken(request.token.trim());
        if (secret == null) {
            return error(Response.Status.BAD_REQUEST, "Ungültiger oder abgelaufener Reset-Link.");
        }

        Long timestamp = secret.getResetTokenTimestamp();
        if (timestamp == null || tools.Time.currentTimeInMillis() - timestamp > resetTokenTtl.toMillis()) {
            return error(Response.Status.BAD_REQUEST,
                    "Dieser Reset-Link ist abgelaufen (max. " + resetTokenTtl.toMinutes() + " Minuten gültig).");
        }

        secret.setPassword(passwordHash);
        secret.setResetToken(null);
        secret.setResetTokenTimestamp(null);
        if (secret.getUser() != null) {
            // A reset proves the old credentials may be compromised: end every session.
            secret.getUser().revokeTokens();
            accountSnapshots.invalidate(secret.getUser().getId());
            authSessions.revokeAllForUser(secret.getUser().getId());
        }
        em.merge(secret);

        return success("Passwort erfolgreich geändert.");
    }
}
