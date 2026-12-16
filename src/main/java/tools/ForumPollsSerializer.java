package tools;

import java.util.List;
import model.Forum.Polls.Polls;
import org.hibernate.Hibernate;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;

/** List responses never initialise polls. Detail reads explicitly load them. */
public class ForumPollsSerializer extends ValueSerializer<List<Polls>> {
    @Override
    public void serialize(List<Polls> polls, JsonGenerator generator, SerializationContext context) {
        generator.writeStartArray();
        if (Hibernate.isInitialized(polls)) {
            for (Polls poll : polls) context.writeValue(generator, poll);
        }
        generator.writeEndArray();
    }
}
