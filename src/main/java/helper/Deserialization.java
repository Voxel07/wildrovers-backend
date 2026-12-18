package helper;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/**
 * Lenient Long: a number or numeric string is parsed; any other string becomes -1, so bean validation
 * (e.g. {@code @Min(0)}) answers with its own message instead of a JSON parse error. Other JSON types
 * become null. JSON null never reaches this deserializer and stays null.
 */
public class Deserialization extends ValueDeserializer<Long> {

    @Override
    public Long deserialize(JsonParser parser, DeserializationContext ctx) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_STRING || token == JsonToken.VALUE_NUMBER_INT || token == JsonToken.VALUE_NUMBER_FLOAT) {
            try {
                return Long.parseLong(parser.getString().trim());
            } catch (NumberFormatException _) {
                return -1L;
            }
        }
        parser.skipChildren();
        return null;
    }
}
