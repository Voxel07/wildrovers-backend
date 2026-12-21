package resources.Forum;

//Datentypen
import java.util.List;

//Quarkus zeug
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

//HTTP Requests
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;

//Logging

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import model.Forum.ForumCategory;
import orm.Forum.ForumCategoryOrm;
import model.Users.Roles;
import tools.AuditLogger;
import tools.Telemetry;



@Path("/forum/category")
@ApplicationScoped
public class ForumCategoryResource {

    @Inject
    ForumCategoryOrm forumCategoryOrm;

    @Inject
    helper.UserPrincipalResolver userPrincipalResolver;

    @GET
    @PermitAll
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public List<ForumCategory> getCategorys(@QueryParam("categoryId") Long categoryId,
            @QueryParam("category") String category) {
        List<ForumCategory> categories;
        if (categoryId != null) {
            Telemetry.attrs("forum.query", "id", "forum.category.id", categoryId);
            categories = forumCategoryOrm.getCategoriesById(categoryId);
        } else if (category != null) {
            Telemetry.attr("forum.query", "name");
            categories = forumCategoryOrm.getCategoriesByName(category);
        } else {
            Telemetry.attr("forum.query", "all");
            categories = forumCategoryOrm.getAllCategories();
        }

        String userRole = Roles.VSISITOR;
        model.User user = userPrincipalResolver.resolveUser();
        if (user != null) {
            userRole = user.getRole();
        }
        final String finalRole = userRole;
        List<ForumCategory> mutableCategories = new java.util.ArrayList<>(categories);
        mutableCategories.removeIf(cat -> {
            String vis = cat.getVisibility();
            if (vis == null || vis.isBlank()) {
                vis = Roles.VSISITOR;
            }
            return !Roles.hasRequiredRole(finalRole, vis);
        });
        return mutableCategories;
    }

    @PUT
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response addCategory(@Valid ForumCategory forumCategory) {
        model.User user = userPrincipalResolver.resolveUser();

        if (user == null) {
            return Response.status(401).entity("Nicht angemeldet").build();
        }
        if (forumCategory == null) {
            return Response.status(400).entity("Fehlender oder falscher Parameter").build();
        }
        if (Roles.VSISITOR.equals(user.getRole()) && !user.getCanCreateCategory()) {
            return Response.status(403).entity("Du hast keine Berechtigung, Kategorien zu verwalten.").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", "Category",
                forumCategory.getCategory());
        return forumCategoryOrm.addCategory(forumCategory, user.getId());
    }

    @POST
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response updateCategory(ForumCategory forumCategory) {
        model.User user = userPrincipalResolver.resolveUser();

        if (user == null) {
            return Response.status(401).entity("Nicht angemeldet").build();
        }
        if (forumCategory == null) {
            return Response.status(400).entity("Fehlender oder falscher Parameter").build();
        }
        if (Roles.VSISITOR.equals(user.getRole()) && !user.getCanCreateCategory()) {
            return Response.status(403).entity("Du hast keine Berechtigung, Kategorien zu verwalten.").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", "Category",
                forumCategory.getId());
        return forumCategoryOrm.updateCategory(forumCategory, user.getId());
    }

    @DELETE
    @RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response deleteCategory(ForumCategory forumCategory) {
        model.User user = userPrincipalResolver.resolveUser();

        if (user == null) {
            return Response.status(401).entity("Nicht angemeldet").build();
        }
        if (forumCategory == null) {
            return Response.status(400).entity("Fehlender oder falscher Parameter").build();
        }
        if (Roles.VSISITOR.equals(user.getRole()) && !user.getCanCreateCategory()) {
            return Response.status(403).entity("Du hast keine Berechtigung, Kategorien zu verwalten.").build();
        }
        AuditLogger.crud(user.getUserName(), user.getId(), "DELETE", "Category",
                forumCategory.getId());
        return forumCategoryOrm.deleteCategory(forumCategory, user.getId());
    }
}
