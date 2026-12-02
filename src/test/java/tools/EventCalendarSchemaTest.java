package tools;

import model.EventCalendarEntry;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.dialect.MariaDBDialect;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EventCalendarSchemaTest {
    @Test
    void retryPayloadMatchesTheMariaDbMigration() {
        try (var services = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", MariaDBDialect.class.getName())
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
                .build()) {
            var metadata = new MetadataSources(services)
                    .addAnnotatedClass(EventCalendarEntry.class)
                    .buildMetadata();
            var column = metadata.getEntityBinding(EventCalendarEntry.class.getName())
                    .getProperty("createPayload").getColumns().getFirst();

            assertEquals("longtext", column.getSqlType(metadata));
        }
    }
}
