package orm.Forum;

//Datentypen
import java.util.List;

//
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.core.Response;
import jakarta.persistence.Query;
import io.quarkus.cache.CacheResult;
import io.quarkus.cache.CacheInvalidateAll;


//Logging

//Zeit
import tools.Time;

//Custom stuff
import model.User;
import model.Forum.ForumCategory;
import model.Users.Roles;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import tools.Telemetry;
@ApplicationScoped
public class ForumCategoryOrm {

    /** Shown when a creator without moderator rights tries to delete a category or topic that still has content. */
    public static final String ONLY_EMPTY_CAN_BE_DELETED = "Nur leere Kategorien/Themen können gelöscht werden.";

    @Inject
    EntityManager em;
    @Inject
    ForumTopicOrm forumTopicOrm;
    @Inject
    tools.HtmlSanitizer htmlSanitizer;

    static final String NAME_LENGTH_MESSAGE = "Category must be between 4 and 35 characters";

    // Entity reads are intentionally uncached: JPA objects must not be shared between requests.
    //Basic GET methods
    @WithSpan
    public List<ForumCategory>getAllCategories(){
        TypedQuery<ForumCategory> query = em.createQuery("SELECT c FROM ForumCategory c LEFT JOIN FETCH c.creator ORDER BY c.position ASC, c.id ASC", ForumCategory.class);
        return query.getResultList();
    }
    @WithSpan
    public List<ForumCategory>getCategoriesByName(String category){
        TypedQuery<ForumCategory> query = em.createQuery("SELECT c FROM ForumCategory c LEFT JOIN FETCH c.creator WHERE c.category = :val", ForumCategory.class);
        query.setParameter("val", category);
        return query.getResultList();
    }
    @WithSpan
    public List<ForumCategory>getCategoriesById(Long id){
        TypedQuery<ForumCategory> query = em.createQuery("SELECT c FROM ForumCategory c LEFT JOIN FETCH c.creator WHERE c.id = :val", ForumCategory.class);
        query.setParameter("val", id);
        return query.getResultList();
    }
    @CacheResult(cacheName = "forum-category-count")
    @WithSpan
    public long getCategoryCnt(){
        Query query = em.createQuery("SELECT COUNT(*) FROM ForumCategory");
        return (Long)query.getSingleResult();
    }

    //CRUD operations for Froum Categorys
    /*
        NOTE: addCategory
        - Checks if the category name allready exists
        - Creates a formated Time stinrg from the local Server time
        - returns success or the error that accured as a string
    */
    @Transactional
    @CacheInvalidateAll.List({
        @CacheInvalidateAll(cacheName = "forum-categories"),
        @CacheInvalidateAll(cacheName = "forum-categories-by-name"),
        @CacheInvalidateAll(cacheName = "forum-categories-by-id"),
        @CacheInvalidateAll(cacheName = "forum-category-count")
    })
    @WithSpan
    public Response addCategory(ForumCategory category, Long userId){
        // Plain text only: HTML in a category name is stripped before the name is checked and stored.
        category.setCategory(tools.HtmlSanitizer.plainText(category.getCategory()));
        if (!validName(category.getCategory())) return Response.status(400).entity(NAME_LENGTH_MESSAGE).build();
        if(!getCategoriesByName(category.getCategory()).isEmpty()) return Response.status(409).entity("Kategorie existiert bereits").build(); //Check if category already exists

        //get corresponding user from db. Exit if not found
        User user = em.find(User.class, userId);
        if(user == null){
            Telemetry.warn("User not found", "user.id", userId);
            return Response.status(401).entity("User nicht gefunden").build();
        }

        if(category.getVisibility() !=null){
            List<String> allowedVis = Roles.getRoles();

            if(!allowedVis.contains(category.getVisibility())) return Response.status(400).entity("Die angegebene Nutzergruppe existiert nicht").build();

            // Ensure that the user's role rank is greater than or equal to the category's target visibility role
            if(!Roles.hasRequiredRole(user.getRole(), category.getVisibility())) {
                return Response.status(403).entity("Die angegebene Nutzergruppe hat mehr Rechte als deine eigene").build();
            }
        }
        else{
            category.setVisibility("Besucher");
        }
        String postRoleError = normalisePostRole(category, category.getPostRole(), user);
        if (postRoleError != null) return Response.status(postRoleError.startsWith("403:") ? 403 : 400)
                .entity(postRoleError.substring(4)).build();

        category.setCreationDate(Time.currentTimeInMillis());

        positionCategory(category, category.getPosition());

        //add Categroy to db
        try {
            em.persist(category);
        } catch (Exception e) {
            Telemetry.error("Adding category failed", e, "user.id", userId);
            return Response.status(500).entity("Error while creating the new Category").build();
        }

        //Update User
        category.setCreator(user);
        category.setTopicCount(0L);
        return Response.status(201).entity("Kategorie erfolgreich erstellt").build();
    }

    private static boolean validName(String name) {
        return name != null && !name.isBlank() && name.length() >= 4 && name.length() <= 35;
    }

    /** Rebuilds a contiguous, zero-based order on insert, move and delete, repairing old gaps. */
    private void positionCategory(ForumCategory category, Long requestedPosition) {
        List<ForumCategory> ordered = new java.util.ArrayList<>(em.createQuery(
                "SELECT c FROM ForumCategory c LEFT JOIN FETCH c.creator ORDER BY c.position ASC, c.id ASC", ForumCategory.class)
                .setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList());
        int oldIndex = ordered.indexOf(category);
        ordered.remove(category);
        int index = requestedPosition == null ? (oldIndex < 0 ? ordered.size() : oldIndex)
                : (int) Math.max(0, Math.min(requestedPosition, ordered.size()));
        ordered.add(index, category);
        for (int i = 0; i < ordered.size(); i++) ordered.get(i).setPosition((long) i);
    }

    @Transactional
    @CacheInvalidateAll.List({
        @CacheInvalidateAll(cacheName = "forum-categories"),
        @CacheInvalidateAll(cacheName = "forum-categories-by-name"),
        @CacheInvalidateAll(cacheName = "forum-categories-by-id"),
        @CacheInvalidateAll(cacheName = "forum-category-count")
    })
    @WithSpan
    public Response updateCategory(ForumCategory forumCategory, Long userId){
        User user = em.find(User.class, userId);
        if(user == null) return Response.status(401).entity("User nicht gefunden").build();

        ForumCategory forumCategoryAusDB = em.find(ForumCategory.class, forumCategory.getId());
        if(forumCategoryAusDB == null) return Response.status(404).entity("Kategorie nicht in der DB gefunden").build();

        User creator = forumCategoryAusDB.getCreatorObj();
        if (creator == null && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Moderatoren dürfen verwaiste Einträge bearbeiten").build();

        if (creator != null && !creator.getId().equals(userId) && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur der Ersteller oder Mods dürfen das").build();


        // Update visibility if set
        if (forumCategory.getVisibility() != null) {
            List<String> allowedVis = Roles.getRoles();
            if (allowedVis.contains(forumCategory.getVisibility())) {
                if (Roles.hasRequiredRole(user.getRole(), forumCategory.getVisibility())) {
                    forumCategoryAusDB.setVisibility(forumCategory.getVisibility());
                } else {
                    return Response.status(403).entity("Die angegebene Nutzergruppe hat mehr Rechte als deine eigene").build();
                }
            } else {
                return Response.status(400).entity("Die angegebene Nutzergruppe existiert nicht").build();
            }
        }

        // Null leaves the post role as it is; an empty value removes it.
        if (forumCategory.getPostRole() != null) {
            String postRoleError = normalisePostRole(forumCategoryAusDB, forumCategory.getPostRole(), user);
            if (postRoleError != null) return Response.status(postRoleError.startsWith("403:") ? 403 : 400)
                    .entity(postRoleError.substring(4)).build();
        }

        if (forumCategory.getCategory() != null) {
            String newName = tools.HtmlSanitizer.plainText(forumCategory.getCategory());
            if (!validName(newName)) return Response.status(400).entity(NAME_LENGTH_MESSAGE).build();
            forumCategoryAusDB.setCategory(newName);
        }
        positionCategory(forumCategoryAusDB, forumCategory.getPosition());

        try{
            em.merge(forumCategoryAusDB);
        }catch(Exception e){
            Telemetry.error("Updating category failed", e, "forum.category.id", forumCategory.getId(), "user.id", userId);
            return Response.status(500).entity("Fehler beim updaten der Kategorie").build();
        }
        return Response.status(200).entity("Kategorie erfolgreich aktualisert").build();
    }
    /**
     * Deletes a category and all its nested topics/posts/answers.
     * Only the category creator or an Admin may delete a category.
     */
    @Transactional
    @CacheInvalidateAll.List({
        @CacheInvalidateAll(cacheName = "forum-categories"),
        @CacheInvalidateAll(cacheName = "forum-categories-by-name"),
        @CacheInvalidateAll(cacheName = "forum-categories-by-id"),
        @CacheInvalidateAll(cacheName = "forum-category-count")
    })
    @WithSpan
    public Response deleteCategory(ForumCategory forumCategory, Long userId){
        User user = em.find(User.class, userId);
        if(user == null) return Response.status(401).entity("User nicht gefunden").build();
        Long categoryId = forumCategory.getId();
        ForumCategory forumCategoryAusDB = em.find(ForumCategory.class, categoryId);
        if(forumCategoryAusDB == null) return Response.status(404).entity("Kategorie nicht in der DB gefunden").build();

        User creator = forumCategoryAusDB.getCreatorObj();
        if (creator == null && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur Moderatoren dürfen verwaiste Einträge bearbeiten").build();

        if (creator != null && !creator.getId().equals(userId) && !model.Users.Roles.isModerator(user.getRole())) return Response.status(403).entity("Nur der Ersteller oder Mods dürfen das").build();

        // Creators who are not moderators may only remove their own category while it is still empty.
        if (!model.Users.Roles.isModerator(user.getRole())
                && em.createQuery("SELECT COUNT(t) FROM ForumTopic t WHERE t.category.id = :id", Long.class)
                        .setParameter("id", categoryId).getSingleResult() > 0) {
            return Response.status(409).entity(ONLY_EMPTY_CAN_BE_DELETED).build();
        }

        try {
            // Clears the persistence context: the category is deleted by id, not through the entity.
            forumTopicOrm.deleteAllTopicsFromCategory(categoryId);
            em.createQuery("DELETE FROM ForumCategory c WHERE c.id = :id").setParameter("id", categoryId).executeUpdate();
            em.flush();
            List<ForumCategory> remaining = em.createQuery(
                    "SELECT c FROM ForumCategory c LEFT JOIN FETCH c.creator ORDER BY c.position ASC, c.id ASC", ForumCategory.class)
                    .setLockMode(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE).getResultList();
            for (int i = 0; i < remaining.size(); i++) remaining.get(i).setPosition((long) i);
        } catch (Exception e) {
            Telemetry.error("Deleting category failed", e, "forum.category.id", forumCategory.getId(), "user.id", userId);
            return Response.status(500).entity("Fehler beim Löschen der Kategorie").build();
        }

        return Response.status(200).entity("Kategorie erfolgreich gelöscht").build();
    }

    @CacheInvalidateAll.List({
        @CacheInvalidateAll(cacheName = "forum-categories"),
        @CacheInvalidateAll(cacheName = "forum-categories-by-name"),
        @CacheInvalidateAll(cacheName = "forum-categories-by-id"),
        @CacheInvalidateAll(cacheName = "forum-category-count")
    })
    @WithSpan
    public void invalidateCategoryCaches(){
    }

    /**
     * Checks and stores who may create topics and posts in a category. Blank means everyone who can
     * read it. A role at or below the visibility adds nothing and is stored as none. Users cannot
     * set a role above their own, which would lock them out of their own category.
     *
     * @return null when stored, else "400:" or "403:" followed by the message for the client
     */
    static String normalisePostRole(ForumCategory category, String postRole, User user) {
        if (postRole == null || postRole.isBlank()) {
            category.setPostRole(null);
            return null;
        }
        if (!Roles.getRoles().contains(postRole)) return "400:Die angegebene Nutzergruppe existiert nicht";
        if (!Roles.hasRequiredRole(user.getRole(), postRole)) {
            return "403:Die angegebene Nutzergruppe hat mehr Rechte als deine eigene";
        }
        String visibility = category.getVisibility() == null || category.getVisibility().isBlank()
                ? Roles.VSISITOR : category.getVisibility();
        category.setPostRole(Roles.hasRequiredRole(visibility, postRole) ? null : postRole);
        return null;
    }
}
