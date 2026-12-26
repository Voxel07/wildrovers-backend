package resources;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

//Datentypen
import java.util.List;

//Quarkus zeug
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

//Logging zeug

//HTTP Requests
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import helper.AccountSnapshotCache;
import model.User;
import model.Users.Credentials;
import orm.AccountDeletion;
import orm.UserOrm;
import orm.UserStatistics;
import tools.ProfileImageStore;
import tools.ProfileImageStore.Kind;
import tools.SignupSettings;
import tools.AuditLogger;
import model.Users.Roles;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.DefaultValue;

//Sicherheits Zeug
// Validator
import jakarta.validation.Valid;
import jakarta.ws.rs.PathParam;
import java.io.File;
import java.util.Locale;
import java.util.function.BiConsumer;
import tools.Telemetry;

@Path("/user")
@RequestScoped
public class UserResouce {

    @Inject
    UserOrm userOrm;

    @Inject
    UserStatistics statistics;

    @Inject
    AccountDeletion accountDeletion;

    @Inject
    ProfileImageStore profileImages;

    @Inject
    AccountSnapshotCache accountSnapshots;

    @Inject
    SignupSettings signupSettings;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @Inject
    tools.HtmlSanitizer htmlSanitizer;

    @Inject
    tools.AsyncMail asyncMail;

    @Inject
    tools.ImageDecodeGate imageDecodeGate;


    /**
     * The current account. Activity counters cost several queries, so they are only
     * computed with {@code ?stats=true} (the profile page).
     */
    @GET
    @Path("/me")
    @io.quarkus.security.Authenticated // disabled accounts get no roles; resolveUser() explains the 403
    @Produces(MediaType.APPLICATION_JSON)
    public Response getMe(@QueryParam("stats") @DefaultValue("false") boolean stats) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Benutzer nicht eingeloggt oder unbekannt").build();
        }
        user.setPendingEmail(userOrm.findPendingEmail(user.getId()));
        // The account comes from findById, which does not compute the yearly-fee fields.
        statistics.populateYearlyFees(user);
        if (!stats) {
            return Response.ok(user).build();
        }
        statistics.populateActivity(user);
        user.setEventsAttendedByYear(statistics.getEventsAttendedByYear(user.getId()));
        user.setAttendedEvents(statistics.getAttendedEvents(user.getId()));
        return Response.ok(user).build();
    }

    @GET
    @Path("/page")
    @RolesAllowed({ Roles.ADMIN, Roles.ALDERMEN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getAdminUserPage(@QueryParam("page") @DefaultValue("0") int page,
            @QueryParam("size") @DefaultValue("25") int size, @QueryParam("year") Integer year,
            @QueryParam("q") String query) {
        int eventYear = year == null ? tools.Time.today().getYear() : year;
        if (page < 0 || size < 1 || size > 100 || page > Integer.MAX_VALUE / size
                || eventYear < 1900 || eventYear > 9999) {
            return Response.status(400).entity("Ungültige Seite, Seitengröße oder Jahr.").build();
        }
        if (query != null && query.length() > 100) {
            return Response.status(400).entity("Der Suchbegriff darf höchstens 100 Zeichen lang sein.").build();
        }
        return Response.ok(statistics.getAdminUserPage(page, size, eventYear, query))
                .header("Cache-Control", "private, no-store").build();
    }

    @GET
    @Path("/forum-activity")
    @RolesAllowed({ Roles.ADMIN, Roles.ALDERMEN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getAdminForumActivity() {
        return Response.ok(statistics.getAdminForumActivity()).header("Cache-Control", "private, no-store").build();
    }

    @POST
    @RolesAllowed({ "Admin", "Vorstand" })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response updateUser(model.Users.UserUpdate user) {
        User admin = userPrincipalResolver.resolveUser();
        if (user == null || user.id == null) {
            return Response.status(400).entity("Benutzer-ID fehlt.").build();
        }
        AuditLogger.crud(admin != null ? admin.getUserName() : "unknown",
                admin != null ? admin.getId() : null,
                "UPDATE", "User", user.id, changedFields(user));
        if (admin != null && Roles.ALDERMEN.equals(admin.getRole())) {
            User target = userOrm.findById(user.id);
            if (target == null) {
                return Response.status(404).entity("Benutzer nicht gefunden.").build();
            }
            if (Roles.ADMIN.equals(target.getRole()) || Roles.ADMIN.equals(user.role)) {
                Telemetry.warn("Vorstand attempted a forbidden Admin account change", "user.id", user.id, "security.event", "forbidden_admin_change");
                return Response.status(403).entity("Vorstand darf Admin-Benutzer weder bearbeiten noch ernennen.").build();
            }
        }
        return userOrm.updateUser(user);
    }

    /** What an account edit sets, for the audit log; never the password itself. */
    private static String changedFields(model.Users.UserUpdate u) {
        StringBuilder fields = new StringBuilder();
        java.util.function.BiConsumer<String, Object> add = (name, value) -> {
            if (value != null) fields.append(fields.isEmpty() ? "" : " ").append(name).append('=').append(value);
        };
        add.accept("userName", u.userName);
        add.accept("role", u.role);
        add.accept("active", u.isActive);
        add.accept("blocked", u.isBlocked);
        add.accept("paid", u.hasPaidCurrentYear);
        add.accept("canCreateCategory", u.canCreateCategory);
        if (u.password != null && !u.password.isBlank()) add.accept("password", "changed");
        return fields.toString();
    }

    @POST
    @Path("/resend-verification")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response resendVerification(Credentials credentials) {
        return userOrm.resendVerification(credentials);
    }

    @PUT
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response addUser(@Valid model.Users.SignupRequest signup) {
        if (!signupSettings.isSignupEnabled()) {
            return Response.status(Response.Status.FORBIDDEN)
                    .entity("Die Registrierung ist derzeit deaktiviert.")
                    .build();
        }
        if (signup == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity("Registrierungsdaten fehlen.").build();
        }
        AuditLogger.crud(signup.userName, null, "REGISTER", "User", signup.userName);
        return userOrm.addUser(signup);
    }

    /**
     * Public endpoint: returns whether new user registrations are currently allowed.
     */
    @GET
    @Path("/signup-status")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response getSignupStatus() {
        ObjectNode result = JsonNodeFactory.instance.objectNode()
                .put("signupEnabled", signupSettings.isSignupEnabled());
        return Response.ok(result).build();
    }

    /**
     * Admin-only: enable or disable new user registrations at runtime.
     */
    @POST
    @Path("/signup-enabled")
    @RolesAllowed({ "Admin", "Vorstand" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response setSignupEnabled(@QueryParam("enabled") boolean enabled) {
        Telemetry.attr("signup.enabled", enabled);
        User admin = userPrincipalResolver.resolveUser();
        AuditLogger.crud(admin != null ? admin.getUserName() : "unknown",
                admin != null ? admin.getId() : null,
                "TOGGLE", "SignupSettings", null, "enabled=" + enabled);
        signupSettings.setSignupEnabled(enabled);
        ObjectNode result = JsonNodeFactory.instance.objectNode()
                .put("signupEnabled", signupSettings.isSignupEnabled());
        return Response.ok(result).build();
    }

    @DELETE
    @Path("/{userId}")
    @RolesAllowed({ "Admin", "Vorstand" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteUser(
            @PathParam("userId") Long userId,
            @QueryParam("deleteAccount") @DefaultValue("true") boolean deleteAccount,
            @QueryParam("deleteEvents") @DefaultValue("true") boolean deleteEvents,
            @QueryParam("deletePosts") @DefaultValue("false") boolean deletePosts,
            @QueryParam("deleteGallery") @DefaultValue("true") boolean deleteGallery,
            @QueryParam("hardDelete") @DefaultValue("false") boolean hardDelete) {
        Telemetry.attrs("user.id", userId, "user.delete.account", deleteAccount, "user.delete.events", deleteEvents,
                "user.delete.posts", deletePosts, "user.delete.gallery", deleteGallery, "user.delete.hard", hardDelete);
        User admin = userPrincipalResolver.resolveUser();
        AuditLogger.crud(admin != null ? admin.getUserName() : "unknown",
                admin != null ? admin.getId() : null,
                "DELETE", "User", userId,
                "hardDelete=" + hardDelete + " events=" + deleteEvents + " posts=" + deletePosts + " gallery=" + deleteGallery);
        // Block Vorstand from deleting Admin users
        if (admin != null && "Vorstand".equals(admin.getRole())) {
            User target = userOrm.findById(userId);
            if (target != null && "Admin".equals(target.getRole())) {
                return Response.status(403).entity("Vorstand darf keine Admin-Benutzer löschen.").build();
            }
        }
        return accountDeletion.deleteUserWithOptions(userId, deleteAccount, deleteEvents, deletePosts, deleteGallery, hardDelete,
                admin != null ? admin.getId() : null);
    }

    @POST
    @Path("/me/profile")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateProfile(User profileData) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Benutzer nicht eingeloggt").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", "Profile",
                user.getId());
        String phrase = null;
        if (profileData.getPhrase() != null) {
            phrase = htmlSanitizer.sanitizeTitle(profileData.getPhrase());
        }
        try {
            UserOrm.ProfileUpdate update = userOrm.updateUserProfile(user.getId(), phrase, profileData.getBirthday(),
                    profileData.getFirstName(), profileData.getLastName(), profileData.getEmail(), profileData.getUserName(),
                    profileData.getJoinedOn(), profileData.getRibbon(), profileData.getRibbonColor());
            if (update.pendingEmail() != null) {
                // The new address is stored only after the code sent there is confirmed.
                asyncMail.emailChange(update.pendingEmail(), update.code());
            }
            userOrm.detach(user);
            User updated = userOrm.findById(user.getId());
            statistics.populateActivity(updated);
            statistics.populateYearlyFees(updated);
            updated.setPendingEmail(userOrm.findPendingEmail(user.getId()));
            return Response.ok(updated).build();
        } catch (IllegalArgumentException e) {
            return Response.status(400).entity(e.getMessage()).build();
        }
    }

    public static class EmailConfirmation {
        public String code;
    }

    /** Confirms a pending e-mail change with the code sent to the new address. */
    @POST
    @Path("/me/email/confirm")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response confirmEmailChange(EmailConfirmation confirmation) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Benutzer nicht eingeloggt").build();
        }
        String problem = userOrm.confirmEmailChange(user.getId(), confirmation != null ? confirmation.code : null);
        if (problem != null) {
            return Response.status(400).entity(problem).build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", "ProfileEmail", user.getId());
        // Built from the committed row: the request already holds the account as it was before.
        String email = userOrm.findEmail(user.getId());
        return Response.ok(JsonNodeFactory.instance.objectNode()
                .put("email", email != null ? email : "")
                .put("message", "Neue E-Mail-Adresse bestätigt.")).build();
    }

    @DELETE
    @Path("/me/email/pending")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    public Response cancelEmailChange() {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Benutzer nicht eingeloggt").build();
        }
        userOrm.cancelEmailChange(user.getId());
        return Response.noContent().build();
    }

    @POST
    @Path("/me/photo")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadPhoto(@jakarta.ws.rs.BeanParam PhotoUploadForm form) {
        return upload(Kind.PHOTO, form, 2, "photoUrl", "Fehler beim Verarbeiten des Fotos",
                userOrm::updateUserPhotoUrl);
    }

    @POST
    @Path("/me/background")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadBackground(@jakarta.ws.rs.BeanParam PhotoUploadForm form) {
        return upload(Kind.BACKGROUND, form, 5, "backgroundUrl", "Fehler beim Verarbeiten des Hintergrundbildes",
                userOrm::updateUserBackgroundUrl);
    }

    private Response upload(Kind kind, PhotoUploadForm form, int maxMegabytes, String urlField, String failure,
            BiConsumer<Long, String> storeUrl) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        if (form == null || form.file == null) {
            return Response.status(400).entity("Keine Datei übermittelt").build();
        }
        if (form.file.size() > maxMegabytes * 1024L * 1024L) {
            return Response.status(400).entity("Datei ist zu groß (max. " + maxMegabytes + "MB)").build();
        }

        try {
            return imageDecodeGate.run(() -> {
                if (!profileImages.save(kind, user.getId(), form.file.uploadedFile())) {
                    return Response.status(400).entity("Ungültiges Bildformat").build();
                }
                String url = "/user/" + kind.name().toLowerCase(Locale.ROOT) + "/" + user.getId()
                        + "?v=" + System.currentTimeMillis();
                storeUrl.accept(user.getId(), url);
                return Response.ok(JsonNodeFactory.instance.objectNode().put(urlField, url)).build();
            });
        } catch (Exception e) {
            Telemetry.error("Failed to upload profile image", e, "image.kind", kind.name());
            return Response.status(500).entity(failure).build();
        }
    }

    @DELETE
    @Path("/me/background")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteBackground() {
        return deleteImage(Kind.BACKGROUND, "Hintergrundbild gelöscht", "Fehler beim Löschen des Hintergrundbildes",
                userOrm::updateUserBackgroundUrl);
    }

    @DELETE
    @Path("/me/photo")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deletePhoto() {
        return deleteImage(Kind.PHOTO, "Profilbild gelöscht", "Fehler beim Löschen des Profilbildes",
                userOrm::updateUserPhotoUrl);
    }

    private Response deleteImage(Kind kind, String done, String failure, BiConsumer<Long, String> storeUrl) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }

        try {
            profileImages.delete(kind, user.getId());
            storeUrl.accept(user.getId(), null);
            return Response.ok(JsonNodeFactory.instance.objectNode().put("message", done)).build();
        } catch (Exception e) {
            Telemetry.error("Failed to delete profile image", e, "image.kind", kind.name());
            return Response.status(500).entity(failure).build();
        }
    }

    @GET
    @Path("/photo/{userId}")
    @PermitAll
    @Produces("image/jpeg")
    public Response getPhoto(@PathParam("userId") Long userId,
            @jakarta.ws.rs.HeaderParam("If-None-Match") String ifNoneMatch,
            @jakarta.ws.rs.HeaderParam("If-Modified-Since") String ifModifiedSince) {
        return serve(Kind.PHOTO, userId, "Photo nicht gefunden", ifNoneMatch, ifModifiedSince);
    }

    @GET
    @Path("/background/{userId}")
    @PermitAll
    @Produces("image/jpeg")
    public Response getBackground(@PathParam("userId") Long userId,
            @jakarta.ws.rs.HeaderParam("If-None-Match") String ifNoneMatch,
            @jakarta.ws.rs.HeaderParam("If-Modified-Since") String ifModifiedSince) {
        return serve(Kind.BACKGROUND, userId, "Hintergrund nicht gefunden", ifNoneMatch, ifModifiedSince);
    }

    /** Profile images are shown only for accounts that are neither blocked nor deactivated. */
    private Response serve(Kind kind, Long userId, String notFound, String ifNoneMatch, String ifModifiedSince) {
        Telemetry.attr("user.id", userId);
        AccountSnapshotCache.Snapshot account = accountSnapshots.get(userId);
        File file = profileImages.file(kind, userId).toFile();
        if (account == null || !account.usable() || !file.isFile()) {
            return Response.status(404).entity(notFound).build();
        }
        return helper.ConditionalFile.respond(file, "image/jpeg", "public, max-age=86400", ifNoneMatch, ifModifiedSince);
    }

    @GET
    @Path("/members")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response getTeamMembers() {
        List<User> members = userOrm.getTeamMembers();
        User currentUser = userPrincipalResolver.resolveUser();
        boolean isTeamMember = currentUser != null
                && model.Users.Roles.hasRequiredRole(currentUser.getRole(), model.Users.Roles.FRESHMAN);
        if (!isTeamMember) {
            return Response.ok(members.stream().map(PublicMember::of).toList()).build();
        }
        return Response.ok(members.stream().map(TeamMember::of).toList()).build();
    }

    /**
     * Explicit public projection: adding a field to User can never leak it here.
     * Registered for reflection because it is only reachable through a {@link Response}
     * entity, which the native-image build cannot see; without it Jackson serializes nothing.
     */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record PublicMember(Long id, String userName, String role, String photoUrl,
            String backgroundUrl, String phrase, String ribbon, String ribbonColor) {
        static PublicMember of(User u) {
            return new PublicMember(u.getId(), u.getUserName(), u.getRole(),
                    u.getPhotoUrl(), u.getBackgroundUrl(), u.getPhrase(), u.getRibbon(), u.getRibbonColor());
        }
    }

    /**
     * What team members see of each other. Contact details, login metadata
     * (IP, country, times), block and fee status stay with the board.
     */
    @io.quarkus.runtime.annotations.RegisterForReflection
    public record TeamMember(Long id, String userName, String role, String firstName, String lastName,
            String photoUrl, String backgroundUrl, String phrase, String ribbon, String ribbonColor,
            java.time.LocalDate birthday,
            Long regDate, java.time.LocalDate joinedOn) {
        static TeamMember of(User u) {
            return new TeamMember(u.getId(), u.getUserName(), u.getRole(), u.getFirstName(), u.getLastName(),
                    u.getPhotoUrl(), u.getBackgroundUrl(), u.getPhrase(), u.getRibbon(), u.getRibbonColor(),
                    u.getBirthday(),
                    u.getRegDate(), u.getJoinedOn());
        }
    }

    public static class PhotoUploadForm {
        @org.jboss.resteasy.reactive.RestForm("file")
        public org.jboss.resteasy.reactive.multipart.FileUpload file;
    }
}
