package tools;

import io.quarkus.arc.Arc;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;

/**
 * Serialises stored forum HTML for a reader: image URLs become absolute and signed
 * (see {@link ForumImageStore#signForOutput(String)}). Only used on content that the
 * resource layer has already authorised for the current reader.
 */
public class ForumContentSerializer extends ValueSerializer<String> {
    @Override
    public void serialize(String content, JsonGenerator generator, SerializationContext ctx) {
        generator.writeString(Arc.container().instance(ForumImageStore.class).get().signForOutput(content));
    }
}
