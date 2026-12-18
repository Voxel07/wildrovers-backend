package resources;

import tools.jackson.databind.node.JsonNodeFactory;

//Quarkus zeug
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

//Logging zeug

//HTTP Requests
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;

import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;

//Eigene Imports
import orm.Secrets.SecretOrm;
import tools.Telemetry;

@Path("/secrets")
@ApplicationScoped
public class SecretRecource {

    @Inject SecretOrm secretOrm;
    @Inject orm.UserOrm userOrm;
    @Inject jakarta.persistence.EntityManager em;
    @Inject tools.AsyncMail asyncMail;
    @Inject helper.AccountSnapshotCache accountSnapshots;
    @Inject orm.AuthSessionOrm authSessions;
    @Inject tools.PasswordRules passwordRules;

    @org.eclipse.microprofile.config.inject.ConfigProperty(name = "app.password-reset.ttl", defaultValue = "30m")
    java.time.Duration resetTokenTtl;

    private static Response json(Response.Status status, String state, String message) {
        return Response.status(status).entity(JsonNodeFactory.instance.objectNode()
                .put("status", state).put("message", message)).build();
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
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("{\"status\":\"error\", \"message\":\"E-Mail und Code müssen ausgefüllt sein\"}")
                    .build();
        }

        String result = secretOrm.verifyUser(request.email, request.code);
        if (SecretOrm.VERIFIED.equals(result)) {
            return json(Response.Status.OK, "success", SecretOrm.VERIFIED);
        }
        return json(Response.Status.BAD_REQUEST, "error", result);
    }

    /** Admin tool: marks an account as verified. A POST, because it changes state (CSRF-checked). */
    @POST
    @Path("/auto-verify")
    @RolesAllowed("Admin")
    @Produces(MediaType.APPLICATION_JSON)
    @jakarta.transaction.Transactional
    public Response autoVerify(@QueryParam("username") String username) {
        Telemetry.attr("user.name", username);
        try {
            model.User user = username != null ? userOrm.findByUsername(username) : null;
            if (user != null && user.getSecret() != null) {
                user.getSecret().setIsVerifyed(true);
                em.merge(user.getSecret());
                return json(Response.Status.OK, "success", "Konto " + username + " verifiziert");
            }
        } catch (Exception e) {
            Telemetry.error("Auto-verify failed", e);
            return json(Response.Status.INTERNAL_SERVER_ERROR, "error", "Verifizierung fehlgeschlagen");
        }
        return json(Response.Status.NOT_FOUND, "error", "Benutzer nicht gefunden");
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
            return json(Response.Status.BAD_REQUEST, "error", "E-Mail-Adresse muss ausgefüllt sein");
        }

        // The token is committed before the mail is queued; the mail goes out on a worker thread.
        String recipient = request.email.trim();
        String token = secretOrm.createResetToken(recipient);
        if (token != null) {
            asyncMail.passwordReset(recipient, token);
        }

        // Always return success to prevent email guessing
        return json(Response.Status.OK, "success",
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
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("{\"status\":\"error\", \"message\":\"Token und neues Passwort müssen ausgefüllt sein\"}")
                    .build();
        }

        String invalid = passwordRules.violation(request.password);
        if (invalid != null) {
            return json(Response.Status.BAD_REQUEST, "error", invalid);
        }

        String passwordHash = tools.PasswordHasher.hash(request.password);
        return applyResetPassword(request, passwordHash);
    }

    @jakarta.transaction.Transactional
    Response applyResetPassword(ResetPasswordRequest request, String passwordHash) {
        model.Users.Secret secret = secretOrm.findByResetToken(request.token.trim());
        if (secret == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("{\"status\":\"error\", \"message\":\"Ungültiger oder abgelaufener Reset-Link.\"}")
                    .build();
        }

        Long timestamp = secret.getResetTokenTimestamp();
        if (timestamp != null) {
            long elapsed = tools.Time.currentTimeInMillis() - timestamp;
            if (elapsed > resetTokenTtl.toMillis()) {
                return json(Response.Status.BAD_REQUEST, "error",
                        "Dieser Reset-Link ist abgelaufen (max. " + resetTokenTtl.toMinutes() + " Minuten gültig).");
            }
        } else {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("{\"status\":\"error\", \"message\":\"Ungültiger Reset-Link.\"}")
                    .build();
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

        return Response.ok("{\"status\":\"success\", \"message\":\"Passwort erfolgreich geändert.\"}")
                .build();
    }
}
