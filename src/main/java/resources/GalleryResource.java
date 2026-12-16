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

        // Sanitize user inputs
        gallery.setTitle(htmlSanitizer.sanitizeTitle(gallery.getTitle()));
        gallery.setLocation(htmlSanitizer.sanitizeTitle(gallery.getLocation()));
        gallery.setUrl(gallery.getUrl() == null ? null : gallery.getUrl().trim());
        if (!validAlbumUrl(gallery.getUrl())) {
            return Response.status(400).entity("Eine gültige HTTPS-URL des Fotoalbums ist erforderlich.").build();
        }

        // Basic validation
        if (gallery.getTitle().isBlank() || gallery.getUrl().isBlank() || gallery.getLocation().isBlank() || gallery.getDate() == null) {
            return Response.status(400).entity("Alle Felder müssen ausgefüllt sein.").build();
        }

        try {
            Gallery created = galleryOrm.addGallery(gallery, user.getId());
            notificationService.record("GALLERY", "CREATED", created.getId(), created.getTitle(),
                    frontendUrl + "/galerie", null, false, user.getId());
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

        String albumUrl = gallery.getUrl() == null ? null : gallery.getUrl().trim();
        if (!validAlbumUrl(albumUrl)) {
            return Response.status(400).entity("Eine gültige HTTPS-URL des Fotoalbums ist erforderlich.").build();
        }
        // Validate before changing the managed entity.
        existing.setTitle(htmlSanitizer.sanitizeTitle(gallery.getTitle()));
        existing.setLocation(htmlSanitizer.sanitizeTitle(gallery.getLocation()));
        existing.setUrl(albumUrl);
        existing.setDate(gallery.getDate());

        try {
            Gallery updated = galleryOrm.updateGallery(existing);
            notificationService.record("GALLERY", "UPDATED", updated.getId(), updated.getTitle(),
                    frontendUrl + "/galerie", null, false, user.getId());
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
            notificationService.record("GALLERY", "DELETED", id, existing.getTitle(),
                    frontendUrl + "/galerie", null, false, user.getId());
            return Response.ok().entity("Galerie gelöscht").build();
        } catch (Exception e) {
            Telemetry.error("Deleting gallery failed", e);
            return Response.status(500).entity("Fehler beim Löschen der Galerie").build();
        }
    }
}
