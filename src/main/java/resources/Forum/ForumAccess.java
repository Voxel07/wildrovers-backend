package resources.Forum;

import helper.UserPrincipalResolver;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import model.User;
import model.Users.Roles;

/** Sign-in and permission checks shared by the forum resources. */
final class ForumAccess {
    private ForumAccess() { }

    /** The signed-in account, else 401. */
    static User requireUser(UserPrincipalResolver resolver) {
        User user = resolver.resolveUser();
        if (user == null) {
            throw new WebApplicationException(Response.status(401).entity("Nicht angemeldet").build());
        }
        return user;
    }

    /** Whether the account may create and manage categories and topics at all. */
    static boolean mayManageStructure(User user) {
        return !Roles.VSISITOR.equals(user.getRole()) || user.getCanCreateCategory();
    }
}
