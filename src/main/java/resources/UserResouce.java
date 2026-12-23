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
import model.User;
import orm.UserOrm;
import orm.Forum.ForumPostOrm;
import tools.SignupSettings;
import tools.AuditLogger;
import model.Users.Roles;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.DefaultValue;

//Sicherheits Zeug
// Validator
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.ws.rs.PathParam;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;
import tools.Telemetry;

@Path("/user")
@RequestScoped
public class UserResouce {

    @Inject
    UserOrm userOrm;

    @Inject
    ForumPostOrm forumPostOrm;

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

    @ConfigProperty(name = "user.photos.upload-dir", defaultValue = "${user.home}/wildrovers-uploads/user-photos")
    String uploadDir;

    @ConfigProperty(name = "user.backgrounds.upload-dir", defaultValue = "${user.home}/wildrovers-uploads/profile-backgrounds")
    String backgroundUploadDir;



    @Inject
    Validator validator;

    /**
     * The current account. Activity counters cost five queries, so they are only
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
        userOrm.populateYearlyFees(user);
        if (!stats) {
            return Response.ok(user).build();
        }
        user.setEventsAttended(userOrm.getEventsAttendedCount(user.getId()));
        user.setEventsAttendedByYear(userOrm.getEventsAttendedByYear(user.getId()));
        user.setAttendedEvents(userOrm.getAttendedEvents(user.getId()));
        user.setForumPostCount(userOrm.getForumPostCount(user.getId()));
        user.setForumAnswerCount(userOrm.getForumAnswerCount(user.getId()));
        user.setForumTopicCount(userOrm.getForumTopicCount(user.getId()));
        user.setForumCategoryCount(userOrm.getForumCategoryCount(user.getId()));
        return Response.ok(user).build();
    }

    @GET
    @RolesAllowed({ "Admin", "Vorstand" })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public List<User> getUser(@QueryParam("userId") Long userId, @QueryParam("username") String userName) {
        if (userId != null) {
            Telemetry.attrs("user.query", "id", "user.id", userId);
            return userOrm.getUserById(userId);
        } else if (userName != null) {
            Telemetry.attrs("user.query", "username", "user.name", userName);
            return userOrm.getUserByUsername(userName);
        } else {
            Telemetry.attr("user.query", "all");
            return userOrm.getUsers();
        }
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
        return Response.ok(userOrm.getAdminUserPage(page, size, eventYear, query))
                .header("Cache-Control", "private, no-store").build();
    }

    @GET
    @Path("/forum-activity")
    @RolesAllowed({ Roles.ADMIN, Roles.ALDERMEN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getAdminForumActivity() {
        return Response.ok(userOrm.getAdminForumActivity()).header("Cache-Control", "private, no-store").build();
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
            List<User> targets = userOrm.getUserById(user.id);
            if (targets.isEmpty()) {
                return Response.status(404).entity("Benutzer nicht gefunden.").build();
            }
            if (Roles.ADMIN.equals(targets.getFirst().getRole()) || Roles.ADMIN.equals(user.role)) {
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
        add.accept("active", u.isActive != null ? u.isActive : u.active);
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
    public Response resendVerification(User credentials) {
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
     * Admin-only: delete all forum posts created by a specific user.
     * This is a separate step from deleting the user account itself,
     * so admins can clean up spam posts before or during account removal.
     */
    @DELETE
    @Path("/{userId}/posts")
    @RolesAllowed({ "Admin", "Vorstand" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteAllUserPosts(@PathParam("userId") Long userId) {
        Telemetry.attr("user.id", userId);
        try {
            String result = forumPostOrm.deleteAllPostsFromUser(userId);
            return Response.ok(result).build();
        } catch (Exception e) {
            Telemetry.error("Deleting posts of user failed", e, "user.id", userId);
            return Response.status(500).entity("Fehler beim Löschen der Forumsbeiträge.").build();
        }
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
            List<User> targetUsers = userOrm.getUserById(userId);
            if (!targetUsers.isEmpty() && "Admin".equals(targetUsers.getFirst().getRole())) {
                return Response.status(403).entity("Vorstand darf keine Admin-Benutzer löschen.").build();
            }
        }
        return userOrm.deleteUserWithOptions(userId, deleteAccount, deleteEvents, deletePosts, deleteGallery, hardDelete,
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
            User updated = userOrm.getUserById(user.getId()).getFirst();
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
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        if (form == null || form.file == null) {
            return Response.status(400).entity("Keine Datei übermittelt").build();
        }
        if (form.file.size() > 2 * 1024 * 1024) {
            return Response.status(400).entity("Datei ist zu groß (max. 2MB)").build();
        }

        try {
            return imageDecodeGate.run(() -> storePhoto(user, form));
        } catch (Exception e) {
            Telemetry.error("Failed to upload photo", e);
            return Response.status(500).entity("Fehler beim Verarbeiten des Fotos").build();
        }
    }

    private Response storePhoto(User user, PhotoUploadForm form) throws Exception {
        {
            File uploadedFile = form.file.uploadedFile().toFile();
            BufferedImage original = tools.SafeImageReader.readOriented(uploadedFile, 25_000_000L);
            if (original == null) {
                return Response.status(400).entity("Ungültiges Bildformat").build();
            }

            BufferedImage scaled = scaleImage(original, 400);

            String base = uploadDir.replace("${user.home}", System.getProperty("user.home"));
            java.nio.file.Path dir = Paths.get(base);
            Files.createDirectories(dir);
            java.nio.file.Path destPath = dir.resolve(user.getId() + ".jpg");

            // Converts alpha to a white background and fails loudly if nothing was written.
            tools.SafeImageReader.write(scaled, "jpg", destPath);

            String photoUrl = "/user/photo/" + user.getId() + "?v=" + System.currentTimeMillis();
            userOrm.updateUserPhotoUrl(user.getId(), photoUrl);

            ObjectNode result = JsonNodeFactory.instance.objectNode()
                    .put("photoUrl", photoUrl);
            return Response.ok(result).build();
        }
    }

    @POST
    @Path("/me/background")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadBackground(@jakarta.ws.rs.BeanParam PhotoUploadForm form) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        if (form == null || form.file == null) {
            return Response.status(400).entity("Keine Datei übermittelt").build();
        }
        if (form.file.size() > 5 * 1024 * 1024) {
            return Response.status(400).entity("Datei ist zu groß (max. 5MB)").build();
        }

        try {
            return imageDecodeGate.run(() -> storeBackground(user, form));
        } catch (Exception e) {
            Telemetry.error("Failed to upload background", e);
            return Response.status(500).entity("Fehler beim Verarbeiten des Hintergrundbildes").build();
        }
    }

    private Response storeBackground(User user, PhotoUploadForm form) throws Exception {
        {
            File uploadedFile = form.file.uploadedFile().toFile();
            BufferedImage original = tools.SafeImageReader.readOriented(uploadedFile, 25_000_000L);
            if (original == null) {
                return Response.status(400).entity("Ungültiges Bildformat").build();
            }

            BufferedImage scaled = scaleImage(original, 1200);

            String base = backgroundUploadDir.replace("${user.home}", System.getProperty("user.home"));
            java.nio.file.Path dir = Paths.get(base);
            Files.createDirectories(dir);
            java.nio.file.Path destPath = dir.resolve(user.getId() + "_background.jpg");

            // Converts alpha to a white background and fails loudly if nothing was written.
            tools.SafeImageReader.write(scaled, "jpg", destPath);

            String backgroundUrl = "/user/background/" + user.getId() + "?v=" + System.currentTimeMillis();
            userOrm.updateUserBackgroundUrl(user.getId(), backgroundUrl);

            ObjectNode result = JsonNodeFactory.instance.objectNode()
                    .put("backgroundUrl", backgroundUrl);
            return Response.ok(result).build();
        }
    }

    @DELETE
    @Path("/me/background")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteBackground() {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }

        try {
            String base = backgroundUploadDir.replace("${user.home}", System.getProperty("user.home"));
            java.nio.file.Path filePath = Paths.get(base, user.getId() + "_background.jpg");
            File file = filePath.toFile();
            if (file.exists() && file.isFile()) {
                Files.deleteIfExists(filePath);
            }
            userOrm.updateUserBackgroundUrl(user.getId(), null);

            return Response.ok(JsonNodeFactory.instance.objectNode()
                    .put("message", "Hintergrundbild gelöscht")).build();
        } catch (Exception e) {
            Telemetry.error("Failed to delete background", e);
            return Response.status(500).entity("Fehler beim Löschen des Hintergrundbildes").build();
        }
    }

    @DELETE
    @Path("/me/photo")
    @RolesAllowed({ "Besucher", "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deletePhoto() {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }

        try {
            String base = uploadDir.replace("${user.home}", System.getProperty("user.home"));
            java.nio.file.Path filePath = Paths.get(base, user.getId() + ".jpg");
            File file = filePath.toFile();
            if (file.exists() && file.isFile()) {
                Files.deleteIfExists(filePath);
            }
            userOrm.updateUserPhotoUrl(user.getId(), null);

            return Response.ok(JsonNodeFactory.instance.objectNode()
                    .put("message", "Profilbild gelöscht")).build();
        } catch (Exception e) {
            Telemetry.error("Failed to delete photo", e);
            return Response.status(500).entity("Fehler beim Löschen des Profilbildes").build();
        }
    }

    @GET
    @Path("/photo/{userId}")
    @PermitAll
    @Produces("image/jpeg")
    public Response getPhoto(@PathParam("userId") Long userId,
            @jakarta.ws.rs.HeaderParam("If-None-Match") String ifNoneMatch,
            @jakarta.ws.rs.HeaderParam("If-Modified-Since") String ifModifiedSince) {
        Telemetry.attr("user.id", userId);
        if (!userOrm.isListed(userId)) {
            return Response.status(404).entity("Photo nicht gefunden").build();
        }
        String base = uploadDir.replace("${user.home}", System.getProperty("user.home"));
        File file = Paths.get(base, userId + ".jpg").toFile();
        if (!file.exists() || !file.isFile()) {
            return Response.status(404).entity("Photo nicht gefunden").build();
        }
        return helper.ConditionalFile.respond(file, "image/jpeg", "public, max-age=86400", ifNoneMatch, ifModifiedSince);
    }

    @GET
    @Path("/background/{userId}")
    @PermitAll
    @Produces("image/jpeg")
    public Response getBackground(@PathParam("userId") Long userId,
            @jakarta.ws.rs.HeaderParam("If-None-Match") String ifNoneMatch,
            @jakarta.ws.rs.HeaderParam("If-Modified-Since") String ifModifiedSince) {
        Telemetry.attr("user.id", userId);
        if (!userOrm.isListed(userId)) {
            return Response.status(404).entity("Hintergrund nicht gefunden").build();
        }
        String base = backgroundUploadDir.replace("${user.home}", System.getProperty("user.home"));
        File file = Paths.get(base, userId + "_background.jpg").toFile();
        if (!file.exists() || !file.isFile()) {
            return Response.status(404).entity("Hintergrund nicht gefunden").build();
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
            Long regDate, java.time.LocalDate joinedOn, Integer visitedOps) {
        static TeamMember of(User u) {
            return new TeamMember(u.getId(), u.getUserName(), u.getRole(), u.getFirstName(), u.getLastName(),
                    u.getPhotoUrl(), u.getBackgroundUrl(), u.getPhrase(), u.getRibbon(), u.getRibbonColor(),
                    u.getBirthday(),
                    u.getRegDate(), u.getJoinedOn(), u.getVisitedOps());
        }
    }

    private BufferedImage scaleImage(BufferedImage src, int maxDim) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= maxDim && h <= maxDim)
            return src;
        double ratio = (double) maxDim / Math.max(w, h);
        int newW = (int) Math.round(w * ratio);
        int newH = (int) Math.round(h * ratio);
        BufferedImage scaled = new BufferedImage(newW, newH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        // JPEG has no alpha: paint transparent areas white instead of black.
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, newW, newH);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, newW, newH, null);
        g.dispose();
        return scaled;
    }

    public static class PhotoUploadForm {
        @org.jboss.resteasy.reactive.RestForm("file")
        public org.jboss.resteasy.reactive.multipart.FileUpload file;
    }
}
