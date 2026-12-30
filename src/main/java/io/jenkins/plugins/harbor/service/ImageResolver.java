package io.jenkins.plugins.harbor.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import hudson.EnvVars;
import hudson.Launcher;
import hudson.model.Run;
import hudson.util.ArgumentListBuilder;
import io.jenkins.plugins.harbor.HarborException;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.steps.ImageInfoExtractionException;
import io.jenkins.plugins.harbor.util.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves the built container image reference and digest from an explicit full image name
 * (using {@code docker inspect}) or from recent build console output.
 */
public class ImageResolver {
    public static final int MAX_LOG_LINES = 1000;
    private static final Pattern BUILD_IMAGE_NAME_PATTERN = Pattern.compile("#(\\d+) naming to (\\S+) .*done");
    private static final Pattern BUILD_IMAGE_DIGEST_PATTERN =
            Pattern.compile("(\\d+): digest: (sha256:[a-f0-9]+) size: (\\d+)");
    private static final Pattern BUILDX_IMAGE_DIGEST_PATTERN =
            Pattern.compile("^\\s*(?:#(\\d+):?\\s+)?writing image (sha256:[a-f0-9]+).*done");
    private static final Pattern BUILDX_EXPORT_START_PATTERN = Pattern.compile("^\\s*#(\\d+):?\\s+exporting to image");
    private static final Pattern BUILDX_BUILD_START_PATTERN = Pattern.compile("^\\s*#0\\s+building with ");
    private static final Pattern SHA256_DIGEST_PATTERN = Pattern.compile("sha256:[0-9a-fA-F]{64}");

    public ExecutableImage resolve(String fullImageName, Run<?, ?> run, Launcher launcher, EnvVars env)
            throws IOException, InterruptedException {
        return resolve(fullImageName, null, run, launcher, env);
    }

    /**
     * Resolve the image using an optional explicit digest. An explicit digest skips
     * {@code docker inspect}, and can be combined with a console-derived image name when
     * {@code fullImageName} is omitted.
     */
    public ExecutableImage resolve(
            String fullImageName, String imageDigest, Run<?, ?> run, Launcher launcher, EnvVars env)
            throws IOException, InterruptedException {
        String explicitDigest = imageDigest == null ? null : imageDigest.trim();
        if (explicitDigest != null && explicitDigest.isEmpty()) {
            explicitDigest = null;
        }
        if (explicitDigest != null
                && !SHA256_DIGEST_PATTERN.matcher(explicitDigest).matches()) {
            throw new ImageInfoExtractionException(
                    "Invalid image digest: expected sha256 followed by 64 hex characters.");
        }
        String imageName = fullImageName == null ? null : fullImageName.trim();
        String digest = explicitDigest;
        if (imageName == null || imageName.isEmpty()) {
            ConsoleImageInfo consoleImage = parseConsoleImageInfo(run.getLog(MAX_LOG_LINES));
            if (consoleImage == null || consoleImage.imageName == null) {
                throw new ImageInfoExtractionException(
                        "Failed to extract image name or digest from the build console output. " + "Image not found.");
            }
            imageName = consoleImage.imageName;
            if (digest == null) {
                digest = consoleImage.imageDigest;
                if (digest == null || digest.isEmpty()) {
                    digest = getDigestByFullImageName(launcher, env, imageName);
                }
            }
            if (digest == null || digest.isEmpty()) {
                throw new ImageInfoExtractionException(String.format(
                        "Failed to extract image name(%s) or digest(%s). Image not found.", imageName, digest));
            }
            return ExecutableImage.parse(imageName, digest);
        }

        if (digest != null) {
            int embedded = imageName.indexOf('@');
            if (embedded > 0) {
                imageName = imageName.substring(0, embedded);
            }
            return ExecutableImage.parse(imageName, digest);
        }

        if (imageName.contains("@")) {
            // Digest reference: no docker inspect required.
            return ExecutableImage.parse(imageName, null);
        }

        digest = getDigestByFullImageName(launcher, env, imageName);
        if (digest == null || digest.isEmpty()) {
            throw new ImageInfoExtractionException(String.format(
                    "Failed to extract image name(%s) or digest(%s). Image not found.", imageName, digest));
        }
        return ExecutableImage.parse(imageName, digest);
    }

    /**
     * Parse the last BuildKit image name/digest pair from console lines. Intended for pure unit tests.
     */
    public static ExecutableImage parseConsoleLines(List<String> lines) {
        ConsoleImageInfo consoleImage = parseConsoleImageInfo(lines);
        if (consoleImage == null || consoleImage.imageName == null || consoleImage.imageDigest == null) {
            return null;
        }
        return ExecutableImage.parse(consoleImage.imageName, consoleImage.imageDigest);
    }

    static ConsoleImageInfo parseConsoleImageInfo(List<String> lines) {
        if (lines == null) {
            return null;
        }
        String foundImageName = null;
        String foundImageDigest = null;
        String bareDigest = null;
        boolean afterName = false;
        var digestsByStep = new HashMap<String, String>();
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            if (BUILDX_BUILD_START_PATTERN.matcher(line).find()) {
                digestsByStep.clear();
                bareDigest = null;
            }
            Matcher exportStart = BUILDX_EXPORT_START_PATTERN.matcher(line);
            if (exportStart.find()) {
                digestsByStep.remove(exportStart.group(1));
                bareDigest = null;
            }
            Matcher nameMatcher = BUILD_IMAGE_NAME_PATTERN.matcher(line);
            Matcher digestMatcher = BUILD_IMAGE_DIGEST_PATTERN.matcher(line);
            Matcher buildxDigestMatcher = BUILDX_IMAGE_DIGEST_PATTERN.matcher(line);
            if (nameMatcher.find()) {
                foundImageName = nameMatcher.group(2);
                foundImageDigest = digestsByStep.remove(nameMatcher.group(1));
                if (foundImageDigest == null) {
                    foundImageDigest = bareDigest;
                }
                bareDigest = null;
                afterName = true;
                continue;
            }
            // Jenkins inserts an echo marker between successive Pipeline echo messages.
            if (afterName && line.trim().equals("[Pipeline] echo")) {
                continue;
            }
            // Legacy push output is accepted only after the matching name.
            if (afterName && foundImageDigest == null && digestMatcher.find()) {
                foundImageDigest = digestMatcher.group(2);
            }
            afterName = false;
            if (buildxDigestMatcher.find()) {
                if (buildxDigestMatcher.group(1) == null) {
                    bareDigest = buildxDigestMatcher.group(2);
                } else {
                    digestsByStep.put(buildxDigestMatcher.group(1), buildxDigestMatcher.group(2));
                }
            } else {
                bareDigest = null;
            }
        }
        if (foundImageName == null) {
            return null;
        }
        return new ConsoleImageInfo(foundImageName, foundImageDigest);
    }

    static final class ConsoleImageInfo {
        final String imageName;
        final String imageDigest;

        ConsoleImageInfo(String imageName, String imageDigest) {
            this.imageName = imageName;
            this.imageDigest = imageDigest;
        }
    }

    public String getDigestByFullImageName(Launcher launcher, EnvVars env, String fullImageName) {
        ArgumentListBuilder argumentListBuilder = new ArgumentListBuilder();
        argumentListBuilder.add("docker", "inspect", "-f", "{{.RepoDigests}}", fullImageName);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ByteArrayOutputStream error = new ByteArrayOutputStream();

        try {
            int status = launcher.launch()
                    .cmds(argumentListBuilder)
                    .envs(env)
                    .quiet(true)
                    .stdout(output)
                    .stderr(error)
                    .start()
                    .join();
            if (status == 0) {
                return parseDockerInspectRepoDigests(
                        output.toString(Charset.defaultCharset().name()), fullImageName);
            }
            throw new HarborException(
                    String.format("Run docker inspect failed with exit code %d, unable to get image digest.", status));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new HarborException("Run command error, Unable to get command execution results", e);
        }
    }

    /**
     * Parse {@code docker inspect -f '{{.RepoDigests}}'} output. Handles both JSON-encoded arrays
     * (from {@code {{json .RepoDigests}}}) and the plain Go template representation.
     */
    public static String parseDockerInspectRepoDigests(String output, String fullImageName) {
        String trimmed = output == null ? "" : output.trim();
        if (trimmed.isEmpty()) {
            throw new HarborException("Unable to get matching image digest. repoDigests is empty.");
        }
        List<String> entries = parseEntries(trimmed);
        String expectedRepository = repositoryOf(fullImageName);
        for (String entry : entries) {
            int at = entry.lastIndexOf('@');
            if (at <= 0 || at == entry.length() - 1) {
                continue;
            }
            String repository = entry.substring(0, at).trim();
            String digest = entry.substring(at + 1).trim();
            if (repository.equals(expectedRepository)) {
                return digest;
            }
        }
        throw new HarborException(String.format(
                "Unable to get matching image digest for '%s'. repoDigests: %s",
                expectedRepository, abbreviate(trimmed)));
    }

    private static List<String> parseEntries(String trimmed) {
        List<String> entries = new ArrayList<>();
        if (trimmed.startsWith("[")) {
            try {
                String[] parsed = JsonParser.toJava(trimmed, String[].class);
                for (String value : parsed) {
                    if (value != null && !value.trim().isEmpty()) {
                        entries.add(value.trim());
                    }
                }
                return entries;
            } catch (JsonProcessingException ignored) {
                // Fall back to Go template output such as [repo@sha256:... repo2@sha256:...]
            }
        }
        String content = trimmed;
        if (content.startsWith("[") && content.endsWith("]")) {
            content = content.substring(1, content.length() - 1);
        }
        for (String token : content.split("[,\\s]+")) {
            String cleaned = token.replace("\"", "").trim();
            if (!cleaned.isEmpty()) {
                entries.add(cleaned);
            }
        }
        return entries;
    }

    private static String repositoryOf(String fullImageName) {
        String ref = fullImageName == null ? "" : fullImageName.trim();
        int at = ref.lastIndexOf('@');
        if (at > 0) {
            ref = ref.substring(0, at);
        }
        int lastSlash = ref.lastIndexOf('/');
        int lastColon = ref.lastIndexOf(':');
        if (lastColon > lastSlash) {
            ref = ref.substring(0, lastColon);
        }
        return ref;
    }

    private static String abbreviate(String value) {
        return value.length() <= 200 ? value : value.substring(0, 200) + "...";
    }
}
