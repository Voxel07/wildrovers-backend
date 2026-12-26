package resources.Forum;


import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import model.Users.Roles;
import orm.Forum.ForumPage;
import orm.Forum.ForumSearchOrm;
import tools.Telemetry;

/** Forum search and the name suggestions for {@code @mentions}. */
@Path("/forum")
@ApplicationScoped
public class ForumSearchResource {

    @Inject
    ForumSearchOrm forumSearchOrm;

    /** Response header: "true" when the search hit its match limit and older results are missing. */
    public static final String CAPPED_HEADER = "X-Search-Capped";

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    /**
     * Searches titles, posts and answers the reader may see. Every word of {@code q} (at least 2
     * characters, at most 5 words) must occur in the same post or answer. One result per post,
     * newest match first; {@code X-Total-Count} carries the number of matching posts, and
     * {@code X-Search-Capped: true} says that there were more matches than were read.
     */
    @GET
    @Path("/search")
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    public Response search(@QueryParam("q") String query, @QueryParam("page") Integer page,
            @QueryParam("size") Integer size) {
        if (ForumSearchOrm.searchTerms(query).isEmpty()) {
            return Response.status(400).entity("Bitte gib mindestens " + ForumSearchOrm.SEARCH_MIN_TERM
                    + " Zeichen ein.").build();
        }
        model.User user = userPrincipalResolver.resolveUser();
        String role = user != null ? user.getRole() : Roles.VSISITOR;
        Telemetry.attr("forum.search.terms", ForumSearchOrm.searchTerms(query).size());
        ForumSearchOrm.SearchPage result = forumSearchOrm.search(query, Roles.visibleTo(role), page,
                size == null ? 20 : size);
        return Response.ok(result.items())
                .header(ForumPage.TOTAL_HEADER, result.total())
                .header(CAPPED_HEADER, result.capped())
                .build();
    }

    /**
     * Name suggestions for the {@code @} mentions of the editor (see
     * {@link ForumSearchOrm#mentionCandidates}). Signed-in users only.
     */
    @GET
    @Path("/mentions")
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    public Response mentionCandidates(@QueryParam("q") String query) {
        return Response.ok(forumSearchOrm.mentionCandidates(query)).build();
    }
}
