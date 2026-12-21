package io.jenkins.plugins.harbor.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ExecutableImageTest {

    @Test
    void parsesRegistryProjectRepositoryAndTag() {
        ExecutableImage image = ExecutableImage.parse("registry.example.com/library/ubuntu:22.04", "sha256:abc");
        assertEquals("registry.example.com", image.getRegistry());
        assertEquals("library", image.getProject());
        assertEquals("ubuntu", image.getRepository());
        assertEquals("22.04", image.getTag());
        assertEquals("sha256:abc", image.getImageDigest());
    }

    @Test
    void parsesRegistryWithPort() {
        ExecutableImage image = ExecutableImage.parse("registry.example.com:8443/team/ubuntu:latest", "sha256:abc");
        assertEquals("registry.example.com:8443", image.getRegistry());
        assertEquals("team", image.getProject());
        assertEquals("ubuntu", image.getRepository());
        assertEquals("latest", image.getTag());
    }

    @Test
    void parsesNestedRepositoryPath() {
        ExecutableImage image = ExecutableImage.parse("registry.example.com/team/sub/nested/app:1.0", "sha256:abc");
        assertEquals("team", image.getProject());
        assertEquals("sub/nested/app", image.getRepository());
        assertEquals("1.0", image.getTag());
    }

    @Test
    void parsesDigestReferenceWithoutExplicitDigest() {
        ExecutableImage image = ExecutableImage.parse("registry.example.com/team/app@sha256:a1b2c3d4e5f6", null);
        assertEquals("sha256:a1b2c3d4e5f6", image.getImageDigest());
        assertNull(image.getTag());
        assertEquals("team", image.getProject());
        assertEquals("app", image.getRepository());
    }

    @Test
    void digestReferenceWithPortAndStepDigestOverride() {
        ExecutableImage image =
                ExecutableImage.parse("registry.example.com:8443/team/app:1.0@sha256:embedded", "sha256:explicit");
        assertEquals("registry.example.com:8443", image.getRegistry());
        assertEquals("sha256:explicit", image.getImageDigest());
        assertEquals("1.0", image.getTag());
    }

    @Test
    void rejectsMissingOrMalformedReferences() {
        assertThrows(IllegalArgumentException.class, () -> ExecutableImage.parse(null, "sha256:abc"));
        assertThrows(IllegalArgumentException.class, () -> ExecutableImage.parse("  ", "sha256:abc"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExecutableImage.parse("registry.example.com/library/ubuntu:22.04", null));
        assertThrows(IllegalArgumentException.class, () -> ExecutableImage.parse("ubuntu:22.04", "sha256:abc"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExecutableImage.parse("registry.example.com/library", "sha256:abc"));
        assertThrows(
                IllegalArgumentException.class,
                () -> ExecutableImage.parse("registry.example.com//ubuntu:tag", "sha256:abc"));
    }
}
