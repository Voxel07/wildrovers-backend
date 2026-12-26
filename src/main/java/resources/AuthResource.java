package resources;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import helper.AccountStatus;
import helper.AuthCookies;
import helper.OidcRoleMapper;
import helper.UserPrincipalResolver;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.PermitAll;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import model.User;
import model.Users.AuthSession;
import model.Users.Credentials;
import orm.AuthSessionOrm;
import orm.OidcAccounts;
import orm.UserOrm;
import tools.AuditLogger;
import tools.OidcClient;
import tools.Telemetry;


/**
 * Browser sessions. Both login methods end in the same place: a short-lived
 * access JWT in the HttpOnly {@code wr_at} cookie and an opaque, rotating
 * refresh token in the HttpOnly {@code wr_rt} cookie (path {@code /auth}).
 * No token is ever returned in a response body.
 */
@Path("/auth")
@RequestScoped
public class AuthResource {

    @Inject UserOrm userOrm;
    @Inject OidcAccounts oidcAccounts;
    @Inject AuthSessionOrm sessions;
    @Inject AuthCookies cookies;
    @Inject OidcClient oidcClient;
    @Inject OidcRoleMapper roleMapper;
    @Inject UserPrincipalResolver userPrincipalResolver;
    @Inject SecurityIdentity identity;
    @Inject tools.RateLimiter rateLimiter;
    @Inject helper.RequestIpCapture ipCapture;

    public static class OidcCallback {
        public String code;
        public String codeVerifier;
    }

    @POST
    @Path("/login")
    @PermitAll
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response login(Credentials credentials, @HeaderParam("User-Agent") String userAgent) {
        // Only failed attempts count towards the limit: a successful login never consumes it.
        String identifier = null;
        if (credentials != null) {
            identifier = credentials.identifier();
            long retryAfter = rateLimiter.loginRetryAfter(identifier, ipCapture.getClientIp());
            if (retryAfter > 0) {
                return helper.RateLimitFilter.tooManyRequests(retryAfter);
            }
        }
        UserOrm.LoginResult result = userOrm.authenticateLocal(credentials, userAgent);
        if (result.error() != null) {
            if (result.credentialsRejected()) {
                rateLimiter.recordLoginFailure(identifier, ipCapture.getClientIp());
            }
            return result.error();
        }
        User user = result.user();
        AuditLogger.crud(user.getUserName(), user.getId(), "LOGIN", "Session", user.getId(), "method=local");
        AuthSessionOrm.Created created = result.session();
        return withSession(user, created.refreshToken(), created.sessionId());
    }

    @POST
    @Path("/oidc")
    @PermitAll
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response oidcLogin(OidcCallback callback, @HeaderParam("User-Agent") String userAgent) {
        if (callback == null || isBlank(callback.code) || isBlank(callback.codeVerifier)) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Code und Verifier fehlen.").build();
        }
        OidcClient.Tokens tokens;
        try {
            tokens = oidcClient.exchangeCode(callback.code, callback.codeVerifier);
        } catch (OidcClient.GrantRejectedException e) {
            Telemetry.warn("OIDC code exchange rejected", e, "auth.method", "oidc");
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity("Anmeldung fehlgeschlagen. Bitte versuche es erneut.").build();
        } catch (Exception e) {
            Telemetry.error("OIDC code exchange failed", e, "auth.method", "oidc");
            return Response.status(Response.Status.BAD_GATEWAY)
                    .entity("Der Anmeldedienst ist gerade nicht erreichbar.").build();
        }

        OidcAccounts.OidcResolution resolution = oidcAccounts.resolveOidcUser(profile(tokens), roleMapper.mapToRole(tokens.groups()));
        User user = resolution.user();
        if (user == null) {
            return Response.status(resolution.problemStatus()).entity(resolution.problem()).build();
        }
        if (!AccountStatus.isUsable(user)) {
            return denied();
        }
        userOrm.recordLogin(user);
        AuditLogger.crud(user.getUserName(), user.getId(), "LOGIN", "Session", user.getId(), "method=oidc");
        AuthSessionOrm.Created created = sessions.createSession(user.getId(), user.getTokenVersion(),
                AuthSession.METHOD_OIDC, tokens.refreshToken(), tokens.accessExpiresAt(), userAgent);
        return withSession(user, created.refreshToken(), created.sessionId());
    }

    /**
     * Issues a new access token and rotates the refresh token. Without a refresh
     * cookie this is not an error: the visitor simply has no session.
     */
    @POST
    @Path("/refresh")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response refresh(@CookieParam(AuthCookies.REFRESH_COOKIE) String refreshToken) {
        if (isBlank(refreshToken)) {
            return Response.ok(anonymous()).build();
        }
        AuthSessionOrm.Refresh refresh = sessions.rotate(refreshToken);
        if (refresh.outcome() != AuthSessionOrm.Outcome.ROTATED && refresh.outcome() != AuthSessionOrm.Outcome.GRACE) {
            return sessionEnded();
        }
        AuthSession session = refresh.session();

        if (refresh.outcome() == AuthSessionOrm.Outcome.ROTATED && !recheckIdentityProvider(session)) {
            sessions.revoke(session.getId());
            return sessionEnded();
        }

        User user = userOrm.findById(session.getUserId());
        if (user == null || user.getTokenVersion() != session.getTokenVersion()) {
            sessions.revoke(session.getId());
            return sessionEnded();
        }
        // Password sessions of accounts now managed by Authentik would never be re-checked there.
        if (AuthSession.METHOD_LOCAL.equals(session.getLoginMethod()) && user.isOidcLinked()) {
            Telemetry.event("auth.local_session_of_oidc_account_ended", "user.id", user.getId());
            sessions.revoke(session.getId());
            return sessionEnded();
        }
        if (!AccountStatus.isUsable(user)) {
            sessions.revoke(session.getId());
            return denied();
        }
        // In the grace window this repeats the cookie of the first answer, which may never have arrived.
        return withSession(user, refresh.newToken(), session.getId());
    }

    /**
     * Ends this browser's session; {@code all=true} ends every session of the account.
     * Works from the refresh cookie alone, so an expired access token never blocks a logout.
     */
    @POST
    @Path("/logout")
    @PermitAll
    public Response logout(@CookieParam(AuthCookies.REFRESH_COOKIE) String refreshToken,
            @QueryParam("all") @DefaultValue("false") boolean all) {
        AuthSessionOrm.Revoked ended = sessions.revokeByToken(refreshToken);
        if (all && ended != null) {
            userOrm.revokeAllSessions(ended.userId());
            sessions.revokeAllForUser(ended.userId());
        }
        return Response.noContent().cookie(cookies.clearAccess(), cookies.clearRefresh()).build();
    }

    /** Who is logged in. Anonymous visitors get {@code authenticated: false}, not an error. */
    @GET
    @Path("/session")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response session(@CookieParam(AuthCookies.REFRESH_COOKIE) String refreshToken) {
        User user = identity.isAnonymous() ? null : userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.ok(JsonNodeFactory.instance.objectNode().put("authenticated", false)
                    .put("canRefresh", !isBlank(refreshToken)))
                    .header("Cache-Control", "private, no-store").build();
        }
        Long expiresAt = identity.getPrincipal() instanceof org.eclipse.microprofile.jwt.JsonWebToken jwt
                ? jwt.getExpirationTime() * 1000L : null;
        return Response.ok(sessionJson(user, expiresAt)).header("Cache-Control", "private, no-store").build();
    }

    /**
     * For Authentik sessions, re-checks the account at the identity provider once
     * its access token has expired and syncs the role. Returns false when the
     * provider rejects the session; an unreachable provider does not log users out.
     */
    private boolean recheckIdentityProvider(AuthSession session) {
        if (!AuthSession.METHOD_OIDC.equals(session.getLoginMethod())) return true;
        Long expiresAt = session.getIdpAccessExpiresAt();
        if (expiresAt != null && expiresAt > System.currentTimeMillis()) return true;
        String idpRefreshToken = sessions.decryptIdpRefreshToken(session);
        if (idpRefreshToken == null) return true;
        io.quarkus.logging.Log.infof(
                "Re-checking Authentik account mapping for userId=%s session=%s: identity-provider access token %s",
                session.getUserId(), session.getId(),
                expiresAt == null ? "has no known expiry" : "expired at " + java.time.Instant.ofEpochMilli(expiresAt));
        try {
            OidcClient.Tokens tokens = oidcClient.refresh(idpRefreshToken);
            sessions.updateIdpTokens(session.getId(), tokens.refreshToken(), tokens.accessExpiresAt());
            OidcAccounts.OidcResolution resolution = oidcAccounts.resolveOidcUser(profile(tokens), roleMapper.mapToRole(tokens.groups()));
            if (resolution.user() == null) {
                io.quarkus.logging.Log.warnf("Authentik re-check ended session %s of userId=%s: %s",
                        session.getId(), session.getUserId(), resolution.problem());
                return false;
            }
            if (!resolution.user().getId().equals(session.getUserId())) {
                io.quarkus.logging.Log.warnf(
                        "Authentik re-check ended session %s: identity now maps to userId=%s instead of userId=%s",
                        session.getId(), resolution.user().getId(), session.getUserId());
                return false;
            }
            return true;
        } catch (OidcClient.GrantRejectedException e) {
            io.quarkus.logging.Log.infof("Authentik re-check ended session %s of userId=%s: refresh token rejected (%s)",
                    session.getId(), session.getUserId(), e.getMessage());
            Telemetry.event("oidc.session_ended_by_idp", "auth.session.id", session.getId(), "user.id", session.getUserId(), "reason", e.getMessage());
            return false;
        } catch (Exception e) {
            io.quarkus.logging.Log.warnf("Authentik re-check for session %s skipped, identity provider unreachable: %s",
                    session.getId(), e.toString());
            Telemetry.warn("Identity provider unreachable while refreshing session", e, "auth.session.id", session.getId());
            return true;
        }
    }

    private Response withSession(User user, String refreshToken, Long sessionId) {
        String accessToken = JWT.generator(user, cookies.accessTokenTtl(), sessionId);
        long expiresAt = System.currentTimeMillis() + cookies.accessTokenTtl().toMillis();
        Response.ResponseBuilder response = Response.ok(sessionJson(user, expiresAt)).cookie(cookies.access(accessToken));
        if (refreshToken != null) {
            response.cookie(cookies.refresh(refreshToken));
        }
        return response.build();
    }

    private Response sessionEnded() {
        return Response.status(Response.Status.UNAUTHORIZED)
                .entity("Deine Sitzung ist abgelaufen. Bitte melde dich erneut an.")
                .cookie(cookies.clearAccess(), cookies.clearRefresh())
                .build();
    }

    private Response denied() {
        return Response.status(Response.Status.FORBIDDEN)
                .header(AccountStatus.STATUS_HEADER, AccountStatus.STATUS_DENIED)
                .entity(AccountStatus.BLOCKED_MESSAGE)
                .cookie(cookies.clearAccess(), cookies.clearRefresh())
                .build();
    }

    /**
     * {@code accessExpiresIn} (milliseconds left) lets the frontend refresh before the access
     * cookie lapses without trusting the browser's clock; {@code accessExpiresAt} is server time.
     */
    private ObjectNode sessionJson(User user, Long accessExpiresAt) {
        ObjectNode builder = JsonNodeFactory.instance.objectNode()
                .put("authenticated", true)
                .put("userId", user.getId())
                .put("userName", user.getUserName())
                .put("role", user.getRole())
                .put("canCreateCategory", Boolean.TRUE.equals(user.getCanCreateCategory()))
                .put("oidcLinked", user.isOidcLinked());
        if (accessExpiresAt != null) {
            builder.put("accessExpiresAt", accessExpiresAt);
            builder.put("accessExpiresIn", Math.max(0L, accessExpiresAt - System.currentTimeMillis()));
        }
        if (user.getPhotoUrl() != null) {
            builder.put("photoUrl", user.getPhotoUrl());
        } else {
            builder.putNull("photoUrl");
        }
        return builder;
    }

    private static ObjectNode anonymous() {
        return JsonNodeFactory.instance.objectNode().put("authenticated", false);
    }

    private static OidcAccounts.OidcProfile profile(OidcClient.Tokens tokens) {
        return new OidcAccounts.OidcProfile(tokens.issuer(), tokens.subject(), tokens.preferredUsername(),
                tokens.email(), tokens.emailVerified(), tokens.givenName(), tokens.familyName());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
