package io.jenkins.plugins.harbor.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ImageTest {

    @Test
    void parsesTagBasedImageName() {
        Image image = new Image("registry.example.com/library/ubuntu:22.04", "sha256:a1b2c3");
        assertEquals("registry.example.com", image.getRegistry());
        assertEquals("library", image.getProjects());
        assertEquals("ubuntu", image.getRepository());
        assertEquals("sha256:a1b2c3", image.getImageDigest());
    }

    @Test
    void parsesDigestBasedImageName() {
        Image image = new Image("registry.example.com/library/ubuntu@sha256:a1b2c3", "sha256:a1b2c3");
        assertEquals("registry.example.com", image.getRegistry());
        assertEquals("library", image.getProjects());
        assertEquals("ubuntu", image.getRepository());
    }

    @Test
    void rejectsImageNameWithoutRegistry() {
        assertThrows(IllegalArgumentException.class, () -> new Image("ubuntu:22.04", "sha256:a1b2c3"));
    }

    @Test
    void rejectsImageNameWithoutRepository() {
        assertThrows(IllegalArgumentException.class, () -> new Image("registry.example.com/library", "sha256:a1b2c3"));
    }
}
