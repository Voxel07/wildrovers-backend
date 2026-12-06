package resources;

import helper.UserPrincipalResolver;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import model.User;
import model.Users.Roles;
import orm.PackingOrm;
import orm.PackingOrm.CheckInput;
import orm.PackingOrm.EventList;
import orm.PackingOrm.InventoryData;
import orm.PackingOrm.OfferInput;
import orm.PackingOrm.TemplateData;

@Path("/packing")
@RolesAllowed({Roles.FRESHMAN, Roles.MEMBER, Roles.ALDERMEN, Roles.ADMIN})
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class PackingResource {
    @Inject PackingOrm packing;
    @Inject UserPrincipalResolver users;

    public record AttachInput(Long templateId) {}

    @GET
    @Path("/inventory")
    public Response inventory() {
        teamUser();
        return privateResponse(packing.inventory());
    }

    @POST
    @Path("/inventory")
    public InventoryData createInventory(InventoryData input) {
        teamUser();
        return packing.saveInventory(null, input);
    }

    @PUT
    @Path("/inventory/{id}")
    public InventoryData updateInventory(@PathParam("id") Long id, InventoryData input) {
        teamUser();
        return packing.saveInventory(id, input);
    }

    @DELETE
    @Path("/inventory/{id}")
    public void deleteInventory(@PathParam("id") Long id) {
        teamUser();
        packing.deleteInventory(id);
    }

    @GET
    @Path("/templates")
    public Response templates() {
        teamUser();
        return privateResponse(packing.templates(false));
    }

    @POST
    @Path("/templates")
    public TemplateData createTemplate(TemplateData input) {
        teamUser();
        return packing.saveTemplate(null, input);
    }

    @PUT
    @Path("/templates/{id}")
    public TemplateData updateTemplate(@PathParam("id") Long id, TemplateData input) {
        teamUser();
        return packing.saveTemplate(id, input);
    }

    @DELETE
    @Path("/templates/{id}")
    public void deleteTemplate(@PathParam("id") Long id) {
        teamUser();
        packing.deleteTemplate(id);
    }

    @GET
    @Path("/assemblies")
    public Response assemblies() {
        teamUser();
        return privateResponse(packing.templates(true));
    }

    @POST
    @Path("/assemblies")
    public TemplateData createAssembly(TemplateData input) {
        teamUser();
        return packing.saveTemplate(null, input, true);
    }

    @PUT
    @Path("/assemblies/{id}")
    public TemplateData updateAssembly(@PathParam("id") Long id, TemplateData input) {
        teamUser();
        return packing.saveTemplate(id, input, true);
    }

    @DELETE
    @Path("/assemblies/{id}")
    public void deleteAssembly(@PathParam("id") Long id) {
        teamUser();
        packing.deleteTemplate(id, true);
    }

    @GET
    @Path("/events/{eventId}")
    public Response eventList(@PathParam("eventId") Long eventId) {
        return privateResponse(packing.eventList(eventId, teamUser()));
    }

    /** Copies a template or material set ({@code templateId}) to the event, whatever its name. */
    @POST
    @Path("/events/{eventId}")
    public EventList attach(@PathParam("eventId") Long eventId, AttachInput input) {
        User user = teamUser();
        if (input == null || input.templateId() == null) throw new WebApplicationException("Packliste fehlt.", 400);
        return packing.attach(eventId, input.templateId(), user);
    }

    @PUT
    @Path("/events/{eventId}/lists/{listId}")
    public EventList updateEventList(@PathParam("eventId") Long eventId, @PathParam("listId") Long listId,
                                     TemplateData input) {
        return packing.updateEventList(eventId, listId, input, teamUser());
    }

    @DELETE
    @Path("/events/{eventId}/lists/{listId}")
    public EventList detach(@PathParam("eventId") Long eventId, @PathParam("listId") Long listId) {
        return packing.detach(eventId, listId, teamUser());
    }

    @PUT
    @Path("/events/{eventId}/items/{itemId}")
    public EventList setCheck(@PathParam("eventId") Long eventId, @PathParam("itemId") Long itemId, CheckInput input) {
        return packing.saveCheck(eventId, itemId, teamUser(), input);
    }

    @POST
    @Path("/events/{eventId}/offers")
    public EventList createOffer(@PathParam("eventId") Long eventId, OfferInput input) {
        return packing.saveOffer(eventId, null, teamUser(), input);
    }

    @PUT
    @Path("/events/{eventId}/offers/{offerId}")
    public EventList updateOffer(@PathParam("eventId") Long eventId, @PathParam("offerId") Long offerId, OfferInput input) {
        return packing.saveOffer(eventId, offerId, teamUser(), input);
    }

    @DELETE
    @Path("/events/{eventId}/offers/{offerId}")
    public EventList deleteOffer(@PathParam("eventId") Long eventId, @PathParam("offerId") Long offerId) {
        return packing.deleteOffer(eventId, offerId, teamUser());
    }

    private static Response privateResponse(Object body) {
        return Response.ok(body).header("Cache-Control", "private, no-store").build();
    }

    private User teamUser() {
        User user = users.resolveUser();
        if (user == null) throw new WebApplicationException(401);
        if (!Roles.hasRequiredRole(user.getRole(), Roles.FRESHMAN)) throw new WebApplicationException(403);
        return user;
    }
}
