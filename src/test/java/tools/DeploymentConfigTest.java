package tools;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A setting only takes effect in production when docker-compose.yml passes it into the container.
 * Several documented ones did not, which nobody notices: the backend just keeps its default.
 */
class DeploymentConfigTest {
    /** Not meant to be set in production, each for the reason given. */
    private static final Set<String> NOT_PASSED = Set.of(
            "SQL_PASSOWRD",        // old misspelling of SQL_PASSWORD, still accepted
            "MANAGEMENT_PORT",     // fixed inside the container
            "APP_RELEASE_VERSION", // part of the image
            "APP_OIDC_AUDIENCE");  // follows the client id

    private static final Pattern PROPERTY = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]+)(?::([^${}]*))?}");
    private static final Pattern COMPOSE = Pattern.compile("(?m)^ {6}([A-Z][A-Z0-9_]+): \"(.*)\"$");
    private static final Pattern COMPOSE_DEFAULT = Pattern.compile("\\$\\{[A-Z0-9_]+:-([^${}]+)}");

    @Test
    void composePassesEverySettingWithTheSameDefault() throws IOException {
        Map<String, String> passed = new TreeMap<>();
        Matcher compose = COMPOSE.matcher(read("docker-compose.yml"));
        while (compose.find()) passed.put(compose.group(1), compose.group(2));

        Set<String> missing = new TreeSet<>();
        Map<String, String> expected = new TreeMap<>();
        Map<String, String> actual = new TreeMap<>();
        String properties = read("src/main/resources/application.properties").lines()
                .filter(line -> !line.startsWith("#")).collect(Collectors.joining("\n"));
        Matcher property = PROPERTY.matcher(properties);
        while (property.find()) {
            String name = property.group(1);
            if (NOT_PASSED.contains(name)) continue;
            if (!passed.containsKey(name)) {
                missing.add(name);
                continue;
            }
            // Addresses differ on purpose: the defaults of the backend are for development on localhost.
            Matcher composeDefault = COMPOSE_DEFAULT.matcher(passed.get(name));
            if (property.group(2) != null && composeDefault.matches() && !composeDefault.group(1).contains("://")
                    && !name.equals("OTEL_DISABLED")) {
                expected.put(name, property.group(2));
                actual.put(name, composeDefault.group(1));
            }
        }
        assertTrue(missing.isEmpty(), "docker-compose.yml does not pass " + missing);
        assertTrue(expected.size() > 30, "the defaults were not found");
        assertEquals(expected, actual);
    }

    @Test
    void envExampleIsAWorkingFileThatComposeUses() throws IOException {
        String compose = read("docker-compose.yml");
        Set<String> unused = new TreeSet<>();
        for (String line : read(".env.example").lines().toList()) {
            Matcher setting = Pattern.compile("^(?:# )?([A-Z][A-Z0-9_]+)=.*").matcher(line);
            if (setting.matches()) {
                if (!compose.contains("${" + setting.group(1))) unused.add(setting.group(1));
            } else {
                assertTrue(line.isEmpty() || line.startsWith("#"), "neither a comment nor a setting: " + line);
            }
        }
        assertTrue(unused.isEmpty(), "docker-compose.yml does not use " + unused);
    }

    /** File name order is the order to apply them in; see migrations/README.md. */
    @Test
    void migrationsSortBehindTheFilesTheyNameAsRequired() throws IOException {
        Path directory = Path.of("migrations");
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".sql")).toList()) {
                Matcher after = Pattern.compile("(?i)\\bafter\\s+(?:migrations/)?(\\d{4}-\\d{2}-\\d{2}_\\w+\\.sql)").matcher(read(file.toString()));
                while (after.find()) {
                    assertTrue(Files.exists(directory.resolve(after.group(1))), file + " names a missing file: " + after.group(1));
                    assertTrue(after.group(1).compareTo(file.getFileName().toString()) < 0,
                            file + " must sort behind " + after.group(1));
                }
            }
        }
    }

    private static String read(String file) throws IOException {
        return Files.readString(Path.of(file)).replace("\r\n", "\n");
    }
}
