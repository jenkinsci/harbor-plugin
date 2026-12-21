package io.jenkins.plugins.harbor.domain;

import java.io.Serializable;
import java.util.Arrays;

/**
 * Immutable parsed container image reference for a Harbor artifact.
 *
 * <p>Supports registry hostnames with ports, Harbor projects, nested repository names,
 * tag references, and digest references. Example references:
 * {@code registry.example.com/library/ubuntu:22.04},
 * {@code registry.example.com:8443/team/sub/repo@sha256:...}.
 */
public class ExecutableImage implements Serializable {
    private static final long serialVersionUID = 1L;

    private final String imageName;
    private final String imageDigest;
    private final String registry;
    private final String project;
    private final String repository;
    private final String tag;

    private ExecutableImage(
            String imageName, String imageDigest, String registry, String project, String repository, String tag) {
        this.imageName = imageName;
        this.imageDigest = imageDigest;
        this.registry = registry;
        this.project = project;
        this.repository = repository;
        this.tag = tag;
    }

    /**
     * Parse an image reference and digest.
     *
     * @param imageReference image reference such as {@code registry/project/repo:tag} or a digest reference
     * @param digest         explicit digest, or {@code null} to use a digest embedded in the reference
     */
    public static ExecutableImage parse(String imageReference, String digest) {
        if (imageReference == null || imageReference.trim().isEmpty()) {
            throw new IllegalArgumentException("Image reference is required");
        }
        String reference = imageReference.trim();
        String namePart = reference;
        String embeddedDigest = null;
        int at = reference.lastIndexOf('@');
        if (at > 0) {
            namePart = reference.substring(0, at);
            embeddedDigest = reference.substring(at + 1);
        }

        String resolvedDigest = digest != null && !digest.trim().isEmpty() ? digest.trim() : embeddedDigest;
        if (resolvedDigest == null || resolvedDigest.trim().isEmpty()) {
            throw new IllegalArgumentException("Image digest is required");
        }

        String tag = null;
        int lastSlash = namePart.lastIndexOf('/');
        int lastColon = namePart.lastIndexOf(':');
        if (lastColon > lastSlash) {
            tag = namePart.substring(lastColon + 1);
            namePart = namePart.substring(0, lastColon);
        }

        String[] parts = namePart.split("/", -1);
        if (parts.length < 3) {
            throw new IllegalArgumentException(
                    "Image parameter process failed, please enter the correct image format: " + imageReference);
        }
        for (String part : parts) {
            if (part.trim().isEmpty()) {
                throw new IllegalArgumentException(
                        "Image parameter process failed, please enter the correct image format: " + imageReference);
            }
        }
        String parsedRegistry = parts[0];
        String parsedProject = parts[1];
        String parsedRepository = String.join("/", Arrays.copyOfRange(parts, 2, parts.length));
        return new ExecutableImage(reference, resolvedDigest, parsedRegistry, parsedProject, parsedRepository, tag);
    }

    public String getImageName() {
        return imageName;
    }

    public String getImageDigest() {
        return imageDigest;
    }

    public String getRegistry() {
        return registry;
    }

    public String getProject() {
        return project;
    }

    /** Backward-compatible alias used by older code. */
    public String getProjects() {
        return project;
    }

    public String getRepository() {
        return repository;
    }

    public String getTag() {
        return tag;
    }

    @Override
    public String toString() {
        return "ExecutableImage{" + "imageName='"
                + imageName + '\'' + ", imageDigest='"
                + imageDigest + '\'' + ", registry='"
                + registry + '\'' + ", project='"
                + project + '\'' + ", repository='"
                + repository + '\'' + ", tag='"
                + tag + '\'' + '}';
    }
}
