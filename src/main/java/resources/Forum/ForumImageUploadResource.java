package resources.Forum;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

// Explicit JAX-RS imports — avoids ambiguity with java.nio.file.Path
import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import model.Users.Roles;

import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;
import tools.ForumImageStore;
import tools.SafeImageReader;

import java.awt.image.BufferedImage;
import java.io.File;
import tools.Telemetry;

/**
 * Accepts image uploads from the Quill editor toolbar.
 * Saves full-res + thumbnail into a temporary directory owned by the uploader and
 * returns signed, absolute URLs for immediate display in the editor. The upload is
 * moved to the post when the post/answer that references it is saved.
 *
 * POST /forum/img/upload   multipart/form-data, field: file
 * Returns: { "url": "https://api…/forum/img/tmp_{userId}_{ts}/thumb/img_0.jpg?exp=…&sig=…" }
 */
@Path("/forum/img")
@ApplicationScoped
public class ForumImageUploadResource {


    @Inject
    ForumImageStore imageStore;

    @Inject
    tools.ForumImageUrls imageUrls;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @Inject
    tools.ImageDecodeGate decodeGate;

    @POST
    @Path("/upload")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response uploadImage(@jakarta.ws.rs.BeanParam UploadForm form) {
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(401).entity("Nicht eingeloggt").build();
        }
        if (form == null || form.file == null) {
            return Response.status(400).entity("Kein Bild übermittelt").build();
        }

        if (form.file.size() > 10L * 1024L * 1024L) {
            return Response.status(400).entity("Bild ist zu gross (max. 10 MB)").build();
        }

        // Temp ID before we know the real postId
        String tempId = "tmp_" + userId + "_" + System.currentTimeMillis();

        try {
            File uploaded = form.file.uploadedFile().toFile();
            String originalName = form.file.fileName();
            String requestedExt = (originalName != null && originalName.contains("."))
                ? originalName.substring(originalName.lastIndexOf('.') + 1)
                : null;
            // Re-encode to a format ImageIO can always write; never trust the client's extension.
            String format = SafeImageReader.outputFormat(requestedExt);

            String filename = java.util.UUID.randomUUID() + "." + format;
            // Upright (EXIF orientation) and at most FULL_MAX_EDGE px, so phone photos are not stored at 40 MP.
            // Decoding and saving hold one of the few decode slots (see ImageDecodeGate).
            BufferedImage original = decodeGate.call(() -> {
                BufferedImage decoded = SafeImageReader.readOriented(uploaded, 40_000_000L, ForumImageStore.FULL_MAX_EDGE, format);
                if (decoded != null) {
                    imageStore.saveImage(decoded, format, tempId, filename, userId);
                }
                return decoded;
            });
            if (original == null) {
                return Response.status(400).entity("Ungültiges Bildformat").build();
            }

            ObjectNode result = JsonNodeFactory.instance.objectNode()
                .put("url", imageUrls.signedUrl(tempId, "thumb", filename))
                .put("fullUrl", imageUrls.signedUrl(tempId, "full", filename))
                .put("tempId", tempId);

            return Response.ok(result).build();

        } catch (jakarta.ws.rs.WebApplicationException e) {
            return e.getResponse();
        } catch (Exception e) {
            Telemetry.error("Image upload failed", e);
            return Response.status(500).entity("Fehler beim Verarbeiten des Bildes").build();
        }
    }

    public static class UploadForm {
        @RestForm("file")
        public FileUpload file;
    }
}
