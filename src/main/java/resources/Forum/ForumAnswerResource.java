package resources.Forum;

import tools.jackson.databind.node.ObjectNode;

//Datentypen
import java.util.List;

//Quarkus zeug
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;


import model.Forum.ForumAnswer;
import orm.Forum.ForumAnswerOrm;
import orm.Forum.ForumPage;
import tools.AuditLogger;

import jakarta.ws.rs.core.Response;
import model.Users.Roles;

//Logging

@Path("/forum/answer")
@ApplicationScoped
public class ForumAnswerResource{

    @Inject
    ForumAnswerOrm forumAnswerOrm;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @Inject
    orm.Forum.ForumPostOrm forumPostOrm;

    @Inject
    orm.Forum.ForumNotifier forumNotifier;

    @GET
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response getAnswers(@QueryParam("answer") Long answerId,
                                        @QueryParam("user")Long userId,
                                        @QueryParam("post")Long postId,
                                        @QueryParam("editor")Long editorId,
                                        @QueryParam("page") Integer page,
                                        @QueryParam("size") Integer size)
    {
        model.User user = userPrincipalResolver.resolveUser();
        String userRole = user != null ? user.getRole() : Roles.VSISITOR;
        ForumPage<ForumAnswer> result = forumAnswerOrm.findAnswers(answerId, postId, userId, editorId,
                Roles.visibleTo(userRole), page, size);
        List<ForumAnswer> answers = result.items();
        if (user != null) forumAnswerOrm.attachMyVotes(answers, user.getId());
        return Response.ok(answers).header(ForumPage.TOTAL_HEADER, result.total()).build();
    }

    /**
     * Where an answer is in its post (0-based {@code index}, oldest first), so a page can open the
     * right answer page: {@code answer} for a link to one answer, {@code since} (epoch ms) for the
     * first answer written after that time. 404 when the post or the named answer is not visible,
     * 204 when no answer was written after {@code since}.
     */
    @GET
    @jakarta.ws.rs.Path("/locate")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response locateAnswer(@QueryParam("post") Long postId, @QueryParam("answer") Long answerId,
            @QueryParam("since") Long since) {
        if (postId == null || (answerId == null && since == null)) {
            return Response.status(400).entity("post und answer oder since müssen angegeben werden").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        String userRole = user != null ? user.getRole() : Roles.VSISITOR;
        if (!forumPostOrm.isVisible(postId, Roles.visibleTo(userRole))) {
            return Response.status(404).entity("Post nicht gefunden").build();
        }
        ObjectNode location = forumAnswerOrm.locate(postId, answerId, since);
        // No answer since then is the usual case for a reader coming back: not an error.
        if (location == null && answerId == null) return Response.noContent().build();
        if (location == null) return Response.status(404).entity("Antwort nicht gefunden").build();
        return Response.ok(location).build();
    }

    /** Likes or dislikes an answer; same rules as {@code /forum/post/vote}. */
    @jakarta.ws.rs.POST
    @jakarta.ws.rs.Path("/vote")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response voteAnswer(@QueryParam("answer") Long answerId, @QueryParam("type") String type) {
        model.User user = userPrincipalResolver.resolveUser();
        if (user == null) return Response.status(401).entity("Nicht angemeldet").build();
        if (answerId == null || type == null) return Response.status(400).entity("answer und type müssen angegeben werden").build();
        // Votes need the same visibility as reading the answer; a hidden answer looks like a missing one.
        if (!forumAnswerOrm.isVisible(answerId, Roles.visibleTo(user.getRole()))) {
            return Response.status(404).entity("Antwort nicht gefunden").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "VOTE", "Answer", answerId, "type=" + type);
        return forumAnswerOrm.voteAnswer(answerId, type, user.getId());
    }
    @PUT
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response addAnswer(ForumAnswer forumAnswer, @QueryParam("post") Long postId){
        Long userId = userPrincipalResolver.resolveUserId();

        if (userId == null) {
            return Response.status(401).entity("Nicht angemeldet").build();
        }
        if (forumAnswer == null) {
            return Response.status(400).entity("Fehlender oder falscher Parameter").build();
        }
        else
        {
            model.User user = userPrincipalResolver.resolveUser();
            AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                    "CREATE", "Answer", postId);
            Response response = forumAnswerOrm.addAnswer(forumAnswer, postId, userId);
            if (response.getStatus() == 201 && response.getEntity() instanceof Long answerId) {
                forumNotifier.answerCreated(answerId, userId);
            }
            return response;
        }
    }

    @POST
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response updateAnswer(ForumAnswer forumAnswer){
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(401).entity("Nicht angemeldet").build();
        }
        if (forumAnswer == null) {
            return Response.status(400).entity("Fehlender oder falscher Parameter").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                "UPDATE", "Answer", forumAnswer.getId());
        Response response = forumAnswerOrm.updateAnswer(forumAnswer, userId);
        if (response.getStatus() == 200) {
            forumNotifier.answerUpdated(forumAnswer.getId(), userId);
        }
        return response;
    }

    @DELETE
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response deleteAnswer(ForumAnswer forumAnswer){
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(401).entity("Nicht angemeldet").build();
        }
        if (forumAnswer == null) {
            return Response.status(400).entity("Fehlender oder falscher Parameter").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                "DELETE", "Answer", forumAnswer.getId());
        return forumAnswerOrm.deleteAnswer(forumAnswer, userId);
    }
}
