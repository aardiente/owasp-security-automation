
package utilities.reporting;

import utilities.EvidenceNames;
import java.util.Locale;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * Loads the settings used by the security reports. Defines the applications, output folders and screenshot rules shared by both report views.
 */
public final class ReportingConfiguration {

    private final Properties settings = new Properties();
    private final Path reportDirectory;
    private final Path screenshotDirectory;
    private final Path zapDirectory;
    private final Path assetSourceDirectory;
    private final String indexFile;
    private final String assessmentPattern;
    private final String testResultsFile;
    private final List<ReportingTarget> targets;

    /**
     * Validates loaded settings and finds report and asset directories relative to the project root.
     *
     * @param properties settings loaded from the project resources or an explicitly selected file
     * @throws IOException if a required property is missing or a configured filename is invalid
     */
    private ReportingConfiguration(Properties properties) throws IOException {
        settings.putAll(properties);

        Path projectRoot = Path.of("").toAbsolutePath().normalize();
        reportDirectory = resolve(projectRoot, required("report.outputDirectory"));
        screenshotDirectory = resolve(projectRoot, required("report.screenshotDirectory"));
        zapDirectory = resolve(projectRoot, required("report.zapDirectory"));
        assetSourceDirectory = resolve(projectRoot, required("report.assetDirectory"));
        indexFile = fileName(required("report.indexFile"));
        assessmentPattern = required("report.assessmentPattern");
        testResultsFile = fileName(required("report.testResultsFile"));

        if (!assessmentPattern.contains("{id}"))
            throw new IOException("report.assessmentPattern must contain {id}.");

        fileName(assessmentPattern.replace("{id}", "example"));
        targets = loadTargets();
    }

    /**
     * Loads reporting configuration from the test project resources or an explicitly selected external file. The external file takes precedence when the runtime setting security.reporting.config is provided.
     *
     * @return validated reporting configuration
     * @throws IOException if configuration cannot be loaded or validated
     */
    public static ReportingConfiguration load() throws IOException {
        Properties loaded = new Properties();
        String override = System.getProperty("security.reporting.config");

        if (override != null && !override.isBlank()) {
            Path path = Path.of(override).toAbsolutePath().normalize();

            if (!Files.isRegularFile(path))
                throw new IOException("Reporting configuration not found: " + path);

            try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                loaded.load(reader);
            }
        } else {
            String resourceName = System.getProperty(
                    "security.reporting.resource", "report-targets.properties");

            try (InputStream stream = ReportingConfiguration.class
                    .getClassLoader().getResourceAsStream(resourceName)) {

                if (stream == null)
                    throw new IOException(
                            "Reporting configuration resource not found: " + resourceName);

                loaded.load(stream);
            }
        }

        return new ReportingConfiguration(loaded);
    }

    /**
     * Reads a required configuration property.
     *
     * @param key the property name
     * @return the trimmed property value
     * @throws IOException if the property is absent or blank
     */
    String required(String key) throws IOException {
        String value = settings.getProperty(key, "").trim();

        if (value.isEmpty())
            throw new IOException("Missing reporting property: " + key);

        return value;
    }

    /**
     * Reads an optional configuration property.
     *
     * @param key the property name
     * @param fallback value used when the property is absent
     * @return the configured value or fallback
     */
    String optional(String key, String fallback) {
        return settings.getProperty(key, fallback).trim();
    }

    /**
     * Returns the directory where generated security assessment reports are stored.
     *
     * @return directory containing generated assessment reports
     */
    Path reportDirectory() {
        return reportDirectory;
    }

    /**
     * Returns the directory containing screenshots captured during automated security tests.
     *
     * @return directory containing screenshot evidence
     */
    public Path screenshotDirectory() {
        return screenshotDirectory;
    }

    /**
     * Returns the configured directory containing CSS and JavaScript resources for generated security reports.
     *
     * @return configured source directory for report resources
     */
    Path assetSourceDirectory() {
        return assetSourceDirectory;
    }

    /**
     * Returns the name of the directory used to store generated report resources.
     *
     * @return name of the generated report resources directory
     */
    String assetFolderName() {
        return assetSourceDirectory.getFileName().toString();
    }

    /**
     * Returns the configured filename for the security assessment index page.
     *
     * @return assessment index filename
     */
    String indexFile() {
        return indexFile;
    }

    /**
     * Returns the configured filename used to store TestNG execution results as CSV.
     *
     * @return configured TestNG results filename
     */
    String testResultsFile() {
        return testResultsFile;
    }

    /**
     * Finds the generated HTML report path for an application.
     *
     * @param id configured application identifier
     * @return path to the application's assessment report
     * @throws IOException if the application identifier or filename is invalid
     */
    Path assessmentFile(String id) throws IOException {
        if (!id.matches("[A-Za-z0-9_-]+"))
            throw new IOException("Invalid reporting target identifier: " + id);

        return reportDirectory.resolve(
                fileName(assessmentPattern.replace("{id}", id)));
    }

    /**
     * Finds a ZAP report filename within the configured report directory.
     *
     * @param fileName name of the report
     * @return path to the ZAP report
     * @throws IOException if the filename is invalid
     */
    public Path zapFile(String fileName) throws IOException {
        return zapDirectory.resolve(fileName(fileName));
    }

    /**
     * Reads target details once through a common schema, in configured order.
     *
     * @return The configured application targets in their defined order.
     */
    List<ReportingTarget> targets() { return targets; }

    /**
     * Validates and loads all configured targets in declaration order.
     *
     * @return An unmodifiable list of validated application targets.
     * @throws IOException If a required target setting is missing or invalid.
     */
    private List<ReportingTarget> loadTargets() throws IOException {
        List<ReportingTarget> targets = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : required("targets").split(",", -1)) {
            String id = raw.trim();
            if (!id.matches("[A-Za-z0-9_-]+") || !seen.add(id))
                throw new IOException("Invalid or duplicate reporting target ID: " + id);
            String prefix = "target." + id + ".";
            targets.add(new ReportingTarget(id, required(prefix + "title"),
                    required(prefix + "package"), required(prefix + "site"),
                    fileName(required(prefix + "zapFile")),
                    evidencePolicy(prefix, id),
                    optionalFile(prefix + "activeZapFile"),
                    optionalFile(prefix + "activeScanFile")));
        }
        return List.copyOf(targets);
    }

    /**
     * Reads and validates the evidence policy for a target.
     *
     * @param prefix The settings prefix for the target.
     * @param id The unique identifier for the target.
     * @return The screenshot folder, naming mode and cleanup settings.
     * @throws IOException If the screenshot settings are invalid.
     */
    private EvidencePolicy evidencePolicy(String prefix, String id) throws IOException {
        String mode = optional(prefix + "screenshotNaming", "timestamp");
        String cleanup = optional(prefix + "screenshotCleanupLegacy", "false");
        if (!cleanup.equalsIgnoreCase("true") && !cleanup.equalsIgnoreCase("false"))
            throw new IOException("Invalid boolean: " + prefix + "screenshotCleanupLegacy");
        try {
            return new EvidencePolicy(fileName(optional(prefix + "screenshotFolder", id)),
                    EvidenceNames.Mode.valueOf(mode.toUpperCase(Locale.ROOT)), Boolean.parseBoolean(cleanup));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid evidence naming mode for " + id + ": " + mode, e);
        }
    }

    /**
     * Finds evidence settings by configured test package; most specific prefix wins.
     *
     * @param testClass The Java class whose screenshots need a policy.
     * @return The matching screenshot policy, or the default policy if no target matches.
     * @throws IOException Declared for I/O errors; matching uses the already-loaded settings.
     */
    public EvidencePolicy evidencePolicyFor(Class<?> testClass) throws IOException {
        String name = testClass.getName();
        return targets().stream().filter(target -> name.startsWith(target.packagePrefix()))
                .max(Comparator.comparingInt(target -> target.packagePrefix().length()))
                .map(ReportingTarget::evidencePolicy)
                .orElseGet(() -> new EvidencePolicy(EvidenceNames.defaultFolder(testClass.getPackageName()),
                        EvidenceNames.Mode.TIMESTAMP, false));
    }

    /**
     * Validates an optional filename if one is provided.
     *
     * @param key The name of the optional filename setting.
     * @return The validated filename, or an empty string if it is not configured.
     * @throws IOException If the configured filename is invalid.
     */
    private String optionalFile(String key) throws IOException {
        String value = optional(key, "");
        return value.isEmpty() ? value : fileName(value);
    }

    /**
     * Finds a configured asset path relative to the working directory.
     *
     * @param key The name of the path setting.
     * @return The resolved path for the requested setting.
     * @throws IOException If the required path setting is missing or blank.
     */
    Path path(String key) throws IOException {
        return resolve(Path.of("").toAbsolutePath().normalize(), required(key));
    }

    /**
     * Reads the CSS and JavaScript resources used by generated reports.
     *
     * @return sorted list of report asset paths
     * @throws IOException if the resource folder is unavailable
     */
    List<Path> assets() throws IOException {
        if (!Files.isDirectory(assetSourceDirectory))
            throw new IOException(
                    "Reporting assets directory not found: " + assetSourceDirectory);

        try (Stream<Path> files = Files.list(assetSourceDirectory)) {
            List<Path> assets = new ArrayList<>(
                    files.filter(Files::isRegularFile)
                            .filter(p -> {
                                String name = p.getFileName().toString().toLowerCase();
                                return name.endsWith(".css") || name.endsWith(".js");
                            }).toList());

            assets.sort(Comparator.comparing(
                    p -> p.getFileName().toString()));

            return assets;
        }
    }

    /**
     * Finds a relative or absolute path.
     *
     * @param base base directory for relative paths
     * @param path configured path
     * @return standardized absolute path
     */
    private static Path resolve(Path base, String path) {
        Path value = Path.of(path);

        return (value.isAbsolute()
                ? value
                : base.resolve(value)).toAbsolutePath().normalize();
    }

    /**
     * Validates a filename to prevent path traversal or absolute paths.
     *
     * @param value filename to validate
     * @return validated filename
     * @throws IOException if the value contains directory components
     */
    private static String fileName(String value) throws IOException {
        Path path = Path.of(value);

        if (path.isAbsolute() ||
                path.getNameCount() != 1 ||
                !path.getFileName().toString().equals(value) ||
                value.equals(".") ||
                value.equals(".."))
            throw new IOException(
                    "Expected a filename without directories: " + value);

        return value;
    }
}
