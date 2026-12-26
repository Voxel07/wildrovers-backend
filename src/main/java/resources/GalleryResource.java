package resources;

import tools.jackson.databind.node.JsonNodeFactory;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.validation.Valid;

import model.Gallery;
import model.User;
import orm.GalleryOrm;
import tools.HtmlSanitizer;
import tools.AuditLogger;
import tools.NotificationService;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.List;
import tools.Telemetry;

@Path("/gallery")
@RequestScoped
public class GalleryResource {


    @Inject
    GalleryOrm galleryOrm;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @Inject
    HtmlSanitizer htmlSanitizer;

    @Inject
    NotificationService notificationService;

    @Inject
    @ConfigProperty(name = "app.frontend-url", defaultValue = "http://localhost:5173")
    String frontendUrl;

    @ConfigProperty(name = "gallery.immich.allowed-host")
    java.util.Optional<String> allowedHost;

    boolean validAlbumUrl(String value) {
        if (value == null || value.length() > 255) return false;
        try {
            java.net.URI uri = new java.net.URI(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                    && allowedHost.map(String::trim).filter(h -> !h.isEmpty())
                        .map(h -> h.equalsIgnoreCase(uri.getHost())).orElse(true);
        } catch (java.net.URISyntaxException _) {
            return false;
        }
    }

    /**
     * Sanitises the user-editable fields in place and validates them.
     *
     * @return an error message for the client, or null if the input is valid
     */
    private String cleanAndValidate(Gallery gallery) {
        gallery.setTitle(htmlSanitizer.sanitizeTitle(gallery.getTitle()));
        gallery.setLocation(htmlSanitizer.sanitizeTitle(gallery.getLocation()));
        gallery.setUrl(gallery.getUrl() == null ? null : gallery.getUrl().trim());
        if (!validAlbumUrl(gallery.getUrl())) {
            return "Eine gültige HTTPS-URL des Fotoalbums ist erforderlich.";
        }
        if (gallery.getTitle().isBlank() || gallery.getLocation().isBlank() || gallery.getDate() == null) {
            return "Alle Felder müssen ausgefüllt sein.";
        }
        return null;
    }

    /** The change is committed: a failed notification must not report it as failed. */
    private void notifyGallery(String action, Gallery album, Long actorId) {
        try {
            notificationService.record("GALLERY", action, album.getId(), album.getTitle(),
                    frontendUrl + "/galerie", null, false, actorId);
        } catch (Exception e) {
            Telemetry.warn("Recording a gallery notification failed", e, "gallery.id", album.getId());
        }
    }

    @GET
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response getAllGalleries() {
        List<Gallery> list = galleryOrm.getAllGalleries();
        User viewer = userPrincipalResolver.resolveUser();
        if (!canSeeAlbumUrls(viewer)) {
            list = list.stream().map(GalleryResource::withoutUrl).toList();
        }
        return Response.ok(list).build();
    }

    /** Album links (shared Immich albums) are for the team: Frischling and above. */
    static boolean canSeeAlbumUrls(User viewer) {
        return viewer != null && model.Users.Roles.hasRequiredRole(viewer.getRole(), model.Users.Roles.FRESHMAN);
    }

    /** A response copy of the album without its link; the managed entity stays untouched. */
    static Gallery withoutUrl(Gallery album) {
        Gallery copy = new Gallery();
        copy.setId(album.getId());
        copy.setTitle(album.getTitle());
        copy.setLocation(album.getLocation());
        copy.setDate(album.getDate());
        copy.setCreator(album.getCreator());
        copy.setUrl(null);
        return copy;
    }

    @ConfigProperty(name = "gallery.immich.drop-url")
    java.util.Optional<String> immichDropUrl;

    /**
     * Immich upload ("drop") link for team members. It is served here instead of being built
     * into the public frontend bundle, where anyone could read it.
     */
    @GET
    @Path("/upload-url")
    @RolesAllowed({ "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getUploadUrl() {
        String url = immichDropUrl.map(String::trim).filter(u -> !u.isEmpty()).orElse(null);
        if (url == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Kein Upload-Link konfiguriert").build();
        }
        return Response.ok(JsonNodeFactory.instance.objectNode().put("url", url)).build();
    }

    @POST
    @RolesAllowed({ "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response addGallery(@Valid Gallery gallery) {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", "Gallery",
                gallery.getTitle());

        String error = cleanAndValidate(gallery);
        if (error != null) {
            return Response.status(400).entity(error).build();
        }

        try {
            Gallery created = galleryOrm.addGallery(gallery, user.getId());
            notifyGallery("CREATED", created, user.getId());
            return Response.status(201).entity(created).build();
        } catch (Exception e) {
            Telemetry.error("Creating gallery failed", e);
            return Response.status(500).entity("Fehler beim Speichern der Galerie").build();
        }
    }

    @PUT
    @Path("/{id}")
    @RolesAllowed({ "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateGallery(@PathParam("id") Long id, @Valid Gallery gallery) {
        Telemetry.attr("gallery.id", id);
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", "Gallery", id);

        Gallery existing = galleryOrm.getGalleryById(id);
        if (existing == null) {
            return Response.status(404).entity("Galerie nicht gefunden").build();
        }

        // Authorization check: creator or Admin
        boolean isCreator = existing.getCreator() != null && existing.getCreator().getId().equals(user.getId());
        if (!isCreator && !model.Users.Roles.isModerator(user.getRole())) {
            return Response.status(403).entity("Nur der Ersteller oder ein Moderator darf dieses Album bearbeiten.")
                    .build();
        }

        // Validate before changing the managed entity.
        String error = cleanAndValidate(gallery);
        if (error != null) {
            return Response.status(400).entity(error).build();
        }
        existing.setTitle(gallery.getTitle());
        existing.setLocation(gallery.getLocation());
        existing.setUrl(gallery.getUrl());
        existing.setDate(gallery.getDate());

        try {
            Gallery updated = galleryOrm.updateGallery(existing);
            notifyGallery("UPDATED", updated, user.getId());
            return Response.ok(updated).build();
        } catch (Exception e) {
            Telemetry.error("Updating gallery failed", e);
            return Response.status(500).entity("Fehler beim Aktualisieren der Galerie").build();
        }
    }

    @DELETE
    @Path("/{id}")
    @RolesAllowed({ "Frischling", "Mitglied", "Vorstand", "Admin" })
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteGallery(@PathParam("id") Long id) {
        Telemetry.attr("gallery.id", id);
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "DELETE", "Gallery", id);

        Gallery existing = galleryOrm.getGalleryById(id);
        if (existing == null) {
            return Response.status(404).entity("Galerie nicht gefunden").build();
        }

        // Authorization check: creator or Admin
        boolean isCreator = existing.getCreator() != null && existing.getCreator().getId().equals(user.getId());
        if (!isCreator && !model.Users.Roles.isModerator(user.getRole())) {
            return Response.status(403).entity("Nur der Ersteller oder ein Moderator darf dieses Album löschen.")
                    .build();
        }

        try {
            galleryOrm.deleteGallery(id);
            notifyGallery("DELETED", existing, user.getId());
            return Response.ok().entity("Galerie gelöscht").build();
        } catch (Exception e) {
            Telemetry.error("Deleting gallery failed", e);
            return Response.status(500).entity("Fehler beim Löschen der Galerie").build();
        }
    }
}
