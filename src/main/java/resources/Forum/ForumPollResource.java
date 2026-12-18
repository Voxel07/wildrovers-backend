package resources.Forum;

import tools.jackson.databind.node.ArrayNode;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import model.Forum.Polls.Polls;
import model.Users.Roles;
import orm.Forum.ForumPollOrm;
import helper.UserPrincipalResolver;
import tools.AuditLogger;
import java.util.List;
import tools.Telemetry;

@Path("/forum/poll")
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
public class ForumPollResource {


    @Inject
    ForumPollOrm forumPollOrm;

    @Inject
    UserPrincipalResolver userPrincipalResolver;

    @POST
    @Path("/create")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    public Response createPoll(@QueryParam("post") Long postId, Polls poll) {
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Nicht angemeldet").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                "CREATE", "Poll", "post=" + postId);
        return forumPollOrm.createPoll(postId, poll, userId);
    }

    @POST
    @Path("/vote")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    public Response vote(@QueryParam("poll") Long pollId, @QueryParam("option") List<Long> optionIds) {
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Nicht angemeldet").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                "VOTE", "Poll", pollId);
        return forumPollOrm.vote(pollId, optionIds, userId);
    }

    @GET
    @Path("/hasVoted")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    public Response hasVoted(@QueryParam("poll") Long pollId) {
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Nicht angemeldet").build();
        }
        boolean voted = forumPollOrm.hasVoted(pollId, userId);
        return Response.ok(voted).build();
    }

    @GET
    @Path("/myVotes")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    public List<Long> getMyVotes(@QueryParam("poll") Long pollId) {
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return java.util.Collections.emptyList();
        }
        return forumPollOrm.getVotedOptionIds(pollId, userId);
    }

    @GET
    @Path("/voters")
    @PermitAll
    public Response getVoters(@QueryParam("poll") Long pollId) {
        Telemetry.attr("poll.id", pollId);
        if (pollId == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity("poll parameter required").build();
        }
        model.User viewer = userPrincipalResolver.resolveUser();
        String viewerRole = viewer != null ? viewer.getRole() : Roles.VSISITOR;
        // Returns voter names per option (empty for anonymous polls); hidden polls look missing
        ArrayNode result = forumPollOrm.getVoterNames(pollId, viewerRole);
        if (result == null) {
            return Response.status(Response.Status.NOT_FOUND).entity("Umfrage nicht gefunden").build();
        }
        return Response.ok(result).build();
    }

    @DELETE
    @Path("/delete")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    public Response deletePoll(@QueryParam("poll") Long pollId) {
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Nicht angemeldet").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                "DELETE", "Poll", pollId);
        return forumPollOrm.deletePoll(pollId, userId);
    }

    @POST
    @Path("/close")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    public Response closePoll(@QueryParam("poll") Long pollId) {
        model.User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Nicht angemeldet").build();
        }
        return forumPollOrm.closePoll(pollId, user);
    }

    @POST
    @Path("/update")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Consumes(MediaType.APPLICATION_JSON)
    public Response updatePoll(@QueryParam("poll") Long pollId, Polls poll) {
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(Response.Status.UNAUTHORIZED).entity("Nicht angemeldet").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                "UPDATE", "Poll", pollId);
        return forumPollOrm.updatePoll(pollId, poll, userId);
    }
}
