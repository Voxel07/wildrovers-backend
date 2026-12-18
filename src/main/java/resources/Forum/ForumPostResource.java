package resources.Forum;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;
//Datentypen
import java.util.List;

//Quarkus zeug
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;


//Logging

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import model.Forum.ForumPost;
import orm.Forum.ForumPage;
import orm.Forum.ForumPostOrm;
import tools.AuditLogger;
import tools.NotificationService;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import model.Users.Roles;
import tools.Telemetry;

@Path("/forum/post")
@ApplicationScoped
public class ForumPostResource {

    @Inject
    ForumPostOrm forumPostOrm;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @Inject
    NotificationService notificationService;

    @Inject
    orm.Forum.ForumNotifier forumNotifier;

    /** Edits of a post notify subscribers at most once in this time (epoch ms), counted from the last news. */
    static final long EDIT_NOTIFICATION_QUIET_MS = 30L * 60 * 1000;

    @Inject
    @ConfigProperty(name = "app.frontend-url", defaultValue = "http://localhost:5173")
    String frontendUrl;

    @GET
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response getPosts( @QueryParam("post") Long postId,
                            @QueryParam("title") String title,
                            @QueryParam("user")Long userId,
                            @QueryParam("topic")Long topicId,
                            @QueryParam("editor")Long editorId,
                            @QueryParam("page") Integer page,
                            @QueryParam("size") Integer size)
    {
        model.User user = userPrincipalResolver.resolveUser();
        String userRole = user != null ? user.getRole() : Roles.VSISITOR;
        Long loggedInUserId = user != null ? user.getId() : null;
        if (postId == null) {
            // Lists only show titles and counters: skip the post bodies.
            ForumPage<orm.Forum.PostSummary> summaries = forumPostOrm.findPostSummaries(topicId, userId, editorId, title,
                    Roles.visibleTo(userRole), page, size);
            List<orm.Forum.PostSummary> rows = summaries.items();
            if (loggedInUserId != null && !rows.isEmpty()) {
                try {
                    java.util.Set<Long> viewedIds = forumPostOrm.getViewedPostIds(
                            rows.stream().map(orm.Forum.PostSummary::id).toList(), loggedInUserId);
                    rows = rows.stream().map(r -> r.withViewed(viewedIds.contains(r.id()))).toList();
                } catch (Exception e) {
                    Telemetry.warn("Failed to set viewed state on posts", e);
                }
            }
            return Response.ok(rows).header(ForumPage.TOTAL_HEADER, summaries.total()).build();
        }
        ForumPage<ForumPost> result = forumPostOrm.findPosts(postId, topicId, userId, editorId, title,
                Roles.visibleTo(userRole), page, size);
        List<ForumPost> mutablePosts = new java.util.ArrayList<>(result.items());

        if (loggedInUserId != null && !mutablePosts.isEmpty()) {
            try {
                java.util.List<Long> postIds = new java.util.ArrayList<>();
                for (ForumPost fp : mutablePosts) {
                    if (fp.getId() != null) postIds.add(fp.getId());
                }
                java.util.Set<Long> viewedIds = forumPostOrm.getViewedPostIds(postIds, loggedInUserId);
                for (ForumPost fp : mutablePosts) {
                    if (viewedIds.contains(fp.getId())) {
                        fp.setViewed(true);
                    }
                }
            } catch (Exception e) {
                Telemetry.warn("Failed to set viewed state on posts", e);
            }
        }
        return Response.ok(mutablePosts).header(ForumPage.TOTAL_HEADER, result.total()).build();
    }

    /**
     * Marks a post as read by the current user. Kept out of GET so that reloads and silent
     * refetches neither change state nor count as new views. Answers with
     * {@code previousViewedAt}: when the user had read the post before (epoch ms, null on the first
     * read), so the page can jump to the first new answer.
     */
    @POST
    @Path("/view")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response recordView(@QueryParam("post") Long postId) {
        model.User user = userPrincipalResolver.resolveUser();
        if (user == null) return Response.status(401).build();
        if (postId == null) return Response.status(400).entity("Es muss ein Post angegeben werden").build();
        if (!forumPostOrm.isVisible(postId, Roles.visibleTo(user.getRole()))) {
            return Response.status(404).entity("Post nicht gefunden").build();
        }
        Long previous = null;
        try {
            previous = forumPostOrm.recordPostView(postId, user.getId()).previousViewedAt();
        } catch (Exception _) {
            // A parallel request recorded the same view first (unique key); nothing to do.
            Telemetry.event("forum.post.view_already_recorded", "forum.post.id", postId);
        }
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        if (previous != null) result.put("previousViewedAt", previous);
        else result.putNull("previousViewedAt");
        return Response.ok(result).build();
    }

    /** Forum notifications only reach subscribers who may read the post's category. */
    private void notifyForum(String action, Long postId, ForumPostOrm.NotificationInfo info, String url, Long actorId) {
        if (info == null) return;
        notificationService.record("FORUM", action, postId, info.title(), url, null, false, actorId,
                info.requiredRole());
    }

    @GET
    @Path("/latest")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response getLatestPost(@QueryParam("topic") Long topicId){
        ForumPost fp = forumPostOrm.getLatestPost(topicId);
        if (fp == null || fp.getId() == null) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }

        String userRole = Roles.VSISITOR;
        model.User user = userPrincipalResolver.resolveUser();
        if (user != null) {
            userRole = user.getRole();
        }

        model.Forum.ForumTopic topic = fp.getTopic();
        if (topic != null) {
            model.Forum.ForumCategory cat = topic.getCategory();
            if (cat != null) {
                String vis = cat.getVisibility();
                if (vis == null || vis.isBlank()) {
                    vis = Roles.VSISITOR;
                }
                if (!Roles.hasRequiredRole(userRole, vis)) {
                    return Response.status(Response.Status.FORBIDDEN).entity("Keine Berechtigung").build();
                }
            }
        }
        return Response.ok(fp).build();
    }


    @PUT
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response addPost(ForumPost forumPost,@QueryParam("topic")Long topicId){
        Long userId = userPrincipalResolver.resolveUserId();

        if(userId == null || forumPost == null)
        {
            return Response.status(401).entity("Fehlender oder falscher Parameter").build();
        }
        else
        {
            model.User user = userPrincipalResolver.resolveUser();
            AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                    "CREATE", "Post", forumPost.getTitle());
            Response response = forumPostOrm.addPost(forumPost, topicId, userId);
            if (response.getStatus() == 201 && response.getEntity() instanceof Long postId) {
                notifyForum("CREATED", postId, forumPostOrm.notificationInfo(postId),
                        frontendUrl + "/Forum/Post/" + postId, userId);
                forumNotifier.postWritten(postId, userId);
            }
            return response;
        }
    }
    @POST
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response updatePost(ForumPost forumPost){
        Long userId = userPrincipalResolver.resolveUserId();

        if (userId == null || forumPost == null) {
            return Response.status(401).entity("Fehlender oder falscher Parameter").build();
        } else {
            model.User user = userPrincipalResolver.resolveUser();
            AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                    "UPDATE", "Post", forumPost.getId());
            Response result = forumPostOrm.updatePost(forumPost, userId);
            if (result.getStatus() == 200) {
                // Several quick edits (typo fixes right after posting) are one piece of news.
                long since = System.currentTimeMillis() - EDIT_NOTIFICATION_QUIET_MS;
                if (!notificationService.recordedSince("FORUM", forumPost.getId(), since)) {
                    notifyForum("UPDATED", forumPost.getId(), forumPostOrm.notificationInfo(forumPost.getId()),
                            frontendUrl + "/Forum/Post/" + forumPost.getId(), userId);
                }
                forumNotifier.postWritten(forumPost.getId(), userId);
            }
            return result;
        }
    }
    @DELETE
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response deletePost(ForumPost forumPost){
        Long userId = userPrincipalResolver.resolveUserId();

        if (userId == null || forumPost == null) {
            return Response.status(401).entity("Fehlender oder falscher Parameter").build();
        } else {
            model.User user = userPrincipalResolver.resolveUser();
            AuditLogger.crud(user != null ? user.getUserName() : "unknown", userId,
                    "DELETE", "Post", forumPost.getId());
            // Title and audience must come from the stored post, before it is deleted.
            ForumPostOrm.NotificationInfo info = forumPostOrm.notificationInfo(forumPost.getId());
            Response result = forumPostOrm.deletePost(forumPost, userId);
            if (result.getStatus() == 200) {
                notifyForum("DELETED", forumPost.getId(), info, frontendUrl + "/Forum", userId);
            }
            return result;
        }
    }

    /** The current user's vote on a post ({@code myVote}: "LIKE", "DISLIKE" or null). */
    @GET
    @Path("/myVote")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response getMyVote(@QueryParam("post") Long postId) {
        Long userId = userPrincipalResolver.resolveUserId();
        if (userId == null) {
            return Response.status(401).entity("Nicht angemeldet").build();
        }
        if (postId == null) {
            return Response.status(400).entity("post parameter required").build();
        }
        model.User viewer = userPrincipalResolver.resolveUser();
        if (viewer == null || !forumPostOrm.isVisible(postId, Roles.visibleTo(viewer.getRole()))) {
            return Response.status(404).entity("Post nicht gefunden").build();
        }
        String myVote = forumPostOrm.getMyVote(postId, userId);
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        if (myVote != null) result.put("myVote", myVote);
        else result.putNull("myVote");
        return Response.ok(result).build();
    }

    @POST
    @Path("/vote")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response votePost(@QueryParam("post") Long postId, @QueryParam("type") String type) {
        Long userId = userPrincipalResolver.resolveUserId();

        if (userId == null || postId == null || type == null) {
            return Response.status(401).entity("Fehlender oder falscher Parameter").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        // Votes need the same visibility as reading the post; a hidden post looks like a missing one.
        if (user == null || !forumPostOrm.isVisible(postId, Roles.visibleTo(user.getRole()))) {
            return Response.status(404).entity("Post nicht gefunden").build();
        }
        AuditLogger.crud(user.getUserName(), userId,
                "VOTE", "Post", postId, "type=" + type);
        return forumPostOrm.votePost(postId, type, userId);
    }

    // ── Moderation (Vorstand, Admin) ──

    /** Pins ({@code pinned=true}) or unpins a post: pinned posts are listed first in their topic. */
    @POST
    @Path("/pin")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response pinPost(@QueryParam("post") Long postId, @QueryParam("pinned") boolean pinned) {
        model.User user = userPrincipalResolver.resolveUser();
        if (user == null || !Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Vorstand und Admins dürfen das").build();
        if (postId == null) return Response.status(400).entity("Es muss ein Post angegeben werden").build();
        AuditLogger.crud(user.getUserName(), user.getId(), pinned ? "PIN" : "UNPIN", "Post", postId);
        return forumPostOrm.setPinned(postId, pinned);
    }

    /** Locks ({@code locked=true}) or unlocks a post: a locked post takes no new answers from members. */
    @POST
    @Path("/lock")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response lockPost(@QueryParam("post") Long postId, @QueryParam("locked") boolean locked) {
        model.User user = userPrincipalResolver.resolveUser();
        if (user == null || !Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Vorstand und Admins dürfen das").build();
        if (postId == null) return Response.status(400).entity("Es muss ein Post angegeben werden").build();
        AuditLogger.crud(user.getUserName(), user.getId(), locked ? "LOCK" : "UNLOCK", "Post", postId);
        return forumPostOrm.setLocked(postId, locked);
    }

    /** Moves a post with everything attached to it into another topic. */
    @POST
    @Path("/move")
    @RolesAllowed({ Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response movePost(@QueryParam("post") Long postId, @QueryParam("topic") Long topicId) {
        model.User user = userPrincipalResolver.resolveUser();
        if (user == null || !Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Vorstand und Admins dürfen das").build();
        if (postId == null || topicId == null) return Response.status(400).entity("Post und Ziel-Thema müssen angegeben werden").build();
        AuditLogger.crud(user.getUserName(), user.getId(), "MOVE", "Post", postId, "topic=" + topicId);
        return forumPostOrm.movePost(postId, topicId, user.getRole());
    }
}
