package resources;

import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import model.Users.Roles;
import orm.TeamRulesOrm;
import tools.AuditLogger;

/**
 * The team rules (Regelwerk) in versions. Team members (Frischling and up) read every version,
 * so changes can be compared; Vorstand and Admin publish new versions and can correct a published
 * one in place (the last edit is shown). Versions are not deleted.
 */
@Path("/rules")
@ApplicationScoped
public class TeamRulesResource {

    @Inject
    TeamRulesOrm teamRulesOrm;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    /** All versions without their text, newest first; {@code current} marks the version in force. */
    @GET
    @Path("/versions")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response listVersions() {
        return Response.ok(teamRulesOrm.listVersions()).build();
    }

    /** The current version with its text; 404 while no version exists. */
    @GET
    @Path("/current")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response current() {
        TeamRulesOrm.VersionDetail detail = teamRulesOrm.find(null);
        return detail == null ? Response.status(404).entity("Es gibt noch kein Regelwerk.").build()
                : Response.ok(detail).build();
    }

    /** One version with its text, by its number. */
    @GET
    @Path("/versions/{number}")
    @RolesAllowed({ Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response version(@PathParam("number") int number) {
        TeamRulesOrm.VersionDetail detail = teamRulesOrm.find(number);
        return detail == null ? Response.status(404).entity("Version nicht gefunden").build()
                : Response.ok(detail).build();
    }

    /** Publishes a new version; it becomes the current one. */
    @POST
    @Path("/versions")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response publish(TeamRulesOrm.NewVersion request) {
        model.User user = userPrincipalResolver.resolveUser();
        if (user == null || !Roles.isModerator(user.getRole())) {
            return Response.status(403).entity("Nur Vorstand und Admins dürfen das Regelwerk ändern.").build();
        }
        TeamRulesOrm.CleanResult cleaned = TeamRulesOrm.clean(request);
        if (cleaned.error() != null) return Response.status(400).entity(cleaned.error()).build();
        TeamRulesOrm.VersionDetail detail;
        try {
            detail = teamRulesOrm.publish(cleaned.version(), user.getUserName());
        } catch (TeamRulesOrm.RulesChangedException e) {
            return Response.status(409).entity(e.getMessage()).build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", "TeamRulesVersion", detail.versionNumber());
        return Response.status(201).entity(detail).build();
    }

    /** Corrects a published version in place: same number, new label, note, date and text. */
    @PUT
    @Path("/versions/{number}")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response update(@PathParam("number") int number, TeamRulesOrm.NewVersion request) {
        model.User user = userPrincipalResolver.resolveUser();
        if (user == null || !Roles.isModerator(user.getRole())) {
            return Response.status(403).entity("Nur Vorstand und Admins dürfen das Regelwerk ändern.").build();
        }
        TeamRulesOrm.CleanResult cleaned = TeamRulesOrm.clean(request);
        if (cleaned.error() != null) return Response.status(400).entity(cleaned.error()).build();
        TeamRulesOrm.VersionDetail detail;
        try {
            detail = teamRulesOrm.update(number, cleaned.version(), user.getUserName());
        } catch (TeamRulesOrm.RulesChangedException e) {
            return Response.status(409).entity(e.getMessage()).build();
        }
        if (detail == null) return Response.status(404).entity("Version nicht gefunden").build();
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", "TeamRulesVersion", number);
        return Response.ok(detail).build();
    }
}
