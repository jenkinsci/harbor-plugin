package io.jenkins.plugins.harbor.steps;

import io.jenkins.plugins.harbor.domain.ExecutableImage;
import java.io.Serializable;

/**
 * Backward-compatible image wrapper. New code should use {@link ExecutableImage}.
 */
@Deprecated
public class Image implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final String IMAGE_FORMAT_PATTERN = "([^/]+)/([^/]+)/([^/]+):([^/]+)";
    public static final String IMAGE_DIGEST_FORMAT_PATTERN = "([^/]+)/([^/]+)/([^/]+)@([^/]+)";
    private final ExecutableImage delegate;

    public Image(String imageName, String imageDigest) {
        this.delegate = ExecutableImage.parse(imageName, imageDigest);
    }

    public String getImageName() {
        return delegate.getImageName();
    }

    public String getImageDigest() {
        return delegate.getImageDigest();
    }

    public String getRegistry() {
        return delegate.getRegistry();
    }

    public String getProjects() {
        return delegate.getProjects();
    }

    public String getRepository() {
        return delegate.getRepository();
    }

    public ExecutableImage toExecutableImage() {
        return delegate;
    }

    @Override
    public String toString() {
        return delegate.toString();
    }
}
