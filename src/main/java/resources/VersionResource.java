package resources;

import jakarta.annotation.security.PermitAll;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Map;
import java.util.Optional;

@Path("/version")
@PermitAll
@Produces(MediaType.APPLICATION_JSON)
public class VersionResource {
    @ConfigProperty(name = "app.release-version")
    Optional<String> releaseVersion;

    @ConfigProperty(name = "quarkus.application.version")
    String applicationVersion;

    @GET
    public Response version() {
        return Response.ok(Map.of("version", releaseVersion.orElse(applicationVersion)))
                .header("Cache-Control", "no-store")
                .build();
    }
}
