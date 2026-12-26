package resources.Forum;

import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import helper.UserPrincipalResolver;
import model.User;
import model.Users.Roles;
import orm.Forum.ForumOrderOrm;
import orm.Forum.ForumOrderDtos;
import orm.Forum.ForumOrderDtos.AddItemsRequest;
import orm.Forum.ForumOrderDtos.DeliveredRequest;
import orm.Forum.ForumOrderDtos.EntryRequest;
import orm.Forum.ForumOrderDtos.HandoutRequest;
import orm.Forum.ForumOrderDtos.OrderRequest;
import orm.Forum.ForumOrderDtos.OrderedRequest;
import orm.Forum.ForumOrderDtos.PaidRequest;
import orm.Forum.ForumOrderDtos.ReceivedRequest;
import tools.AuditLogger;
import tools.Telemetry;

/**
 * Collective orders (Sammelbestellungen) inside forum posts: a list of items members sign up for
 * with a quantity, an overview of what to order and who has paid. Only signed-in users who can
 * read the post see it, because it lists names and payments.
 */
@Path("/forum/order")
@RequestScoped
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({ Roles.VSISITOR, Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN })
public class ForumOrderResource {

    private static final String ENTITY = "CollectiveOrder";

    @Inject
    ForumOrderOrm orderOrm;

    @Inject
    UserPrincipalResolver userPrincipalResolver;

    /** The orders of a post (an empty list when it has none). */
    @GET
    public Response forPost(@QueryParam("post") Long postId) {
        User user = currentUser();
        return Response.ok(orderOrm.forPost(postId, user)).header("Cache-Control", "private, no-store").build();
    }

    @POST
    @Path("/create")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response create(@QueryParam("post") Long postId, OrderRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.create(postId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "CREATE", ENTITY, order.id(), "post=" + postId);
        return Response.status(Response.Status.CREATED).entity(order).build();
    }

    @POST
    @Path("/update")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response update(@QueryParam("order") Long orderId, OrderRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.update(orderId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", ENTITY, orderId);
        return Response.ok(order).build();
    }

    @DELETE
    @Path("/delete")
    public Response delete(@QueryParam("order") Long orderId) {
        User user = currentUser();
        orderOrm.delete(orderId, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "DELETE", ENTITY, orderId);
        return Response.noContent().build();
    }

    @POST
    @Path("/close")
    public Response close(@QueryParam("order") Long orderId) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.close(orderId, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", ENTITY, orderId, "close");
        return Response.ok(order).build();
    }

    @POST
    @Path("/reopen")
    public Response reopen(@QueryParam("order") Long orderId) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.reopen(orderId, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", ENTITY, orderId, "reopen");
        return Response.ok(order).build();
    }

    /** Appends items: the organizer, or members from Frischling up when the order allows it. */
    @POST
    @Path("/items")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response addItems(@QueryParam("order") Long orderId, AddItemsRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.addItems(orderId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", ENTITY, orderId,
                "addItems=" + (req == null || req.items == null ? 0 : req.items.size()));
        return Response.ok(order).build();
    }

    /** Removes an item: the organizer, or the member who added it while nobody else ordered it. */
    @DELETE
    @Path("/item")
    public Response removeItem(@QueryParam("order") Long orderId, @QueryParam("item") Long itemId) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.removeItem(orderId, itemId, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", ENTITY, orderId, "removeItem=" + itemId);
        return Response.ok(order).build();
    }

    /** Sets the quantity of one item for the caller, or (organizer) for another member. */
    @PUT
    @Path("/entry")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response setEntry(@QueryParam("order") Long orderId, EntryRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.setEntry(orderId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "UPDATE", ENTITY, orderId,
                req == null ? null : "item=" + req.itemId + " quantity=" + req.quantity
                        + (req.userId != null ? " for=" + req.userId : ""));
        return Response.ok(order).build();
    }

    /** Marks a member's entries as paid or unpaid (organizer). */
    @PUT
    @Path("/paid")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response setPaid(@QueryParam("order") Long orderId, PaidRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.setPaid(orderId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "TOGGLE", ENTITY, orderId,
                req == null ? null : "member=" + req.userId + " paid=" + req.paid);
        return Response.ok(order).build();
    }

    /** Marks items as ordered at the shop, with the day and an optional tracking link, or not (organizer). */
    @PUT
    @Path("/ordered")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response setOrdered(@QueryParam("order") Long orderId, OrderedRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.setOrdered(orderId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "TOGGLE", ENTITY, orderId,
                req == null ? null : "items=" + req.itemIds + " ordered=" + req.ordered + " on=" + req.orderedOn);
        return Response.ok(order).build();
    }

    /** Marks ordered items as delivered (arrived with the organizer) with the day, or not (organizer). */
    @PUT
    @Path("/delivered")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response setDelivered(@QueryParam("order") Long orderId, DeliveredRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.setDelivered(orderId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "TOGGLE", ENTITY, orderId,
                req == null ? null : "items=" + req.itemIds + " delivered=" + req.delivered + " on=" + req.deliveredOn);
        return Response.ok(order).build();
    }

    /** Hands out (or takes back) all delivered entries of one member (organizer). */
    @PUT
    @Path("/handout")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response setHandout(@QueryParam("order") Long orderId, HandoutRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.setHandedOut(orderId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "TOGGLE", ENTITY, orderId,
                req == null ? null : "member=" + req.userId + " handedOut=" + req.handedOut);
        return Response.ok(order).build();
    }

    /** The caller confirms (or takes back) having received their delivered entries. */
    @PUT
    @Path("/received")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response setReceived(@QueryParam("order") Long orderId, ReceivedRequest req) {
        User user = currentUser();
        ForumOrderDtos.OrderView order = orderOrm.setReceived(orderId, req, user);
        AuditLogger.crud(user.getUserName(), user.getId(), "TOGGLE", ENTITY, orderId,
                req == null ? null : "received=" + req.received);
        return Response.ok(order).build();
    }

    private User currentUser() {
        User user = userPrincipalResolver.resolveUser();
        if (user == null) {
            throw new WebApplicationException(Response.status(401).entity("Nicht angemeldet").build());
        }
        Telemetry.attr("user.id", user.getId());
        return user;
    }
}
