package io.jenkins.plugins.harbor.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.harbor.HarborException;
import io.jenkins.plugins.harbor.domain.ExecutableImage;
import io.jenkins.plugins.harbor.steps.ImageInfoExtractionException;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ImageResolverTest {

    @Test
    void parsesLastBuildKitImageAndDigestPair() {
        ExecutableImage image = ImageResolver.parseConsoleLines(Arrays.asList(
                "#10 naming to registry.example.com/library/ubuntu:22.04 using cache done",
                "12345: digest: sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa size: 100",
                "#12 naming to registry.example.com:8443/team/sub/app:1.0 done",
                "23456: digest: sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb size: 200"));
        assertEquals("registry.example.com:8443", image.getRegistry());
        assertEquals("team", image.getProject());
        assertEquals("sub/app", image.getRepository());
        assertEquals("1.0", image.getTag());
        assertEquals("sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", image.getImageDigest());
    }

    @Test
    void pairsLegacyDigestAcrossPipelineEchoMarkers() {
        String digest = "sha256:" + "a".repeat(64);
        var image = ImageResolver.parseConsoleLines(Arrays.asList(
                "[Pipeline] echo",
                "#12 naming to registry.example.com/library/ubuntu:22.04 using cache done",
                "[Pipeline] echo",
                "12345: digest: " + digest + " size: 100"));
        assertEquals(digest, image.getImageDigest());
    }

    @Test
    void parsesBuildxImageAndDigest() {
        ExecutableImage image = ImageResolver.parseConsoleLines(Arrays.asList(
                "#16 exporting to image",
                "#16 writing image sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc done",
                "#16 naming to registry.example.com/myproject/my/nested/image:1.2.3 done",
                "#16 DONE 0.0s"));
        assertEquals("registry.example.com", image.getRegistry());
        assertEquals("myproject", image.getProject());
        assertEquals("my/nested/image", image.getRepository());
        assertEquals("1.2.3", image.getTag());
        assertEquals("sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc", image.getImageDigest());
    }

    @Test
    void exposesPartialConsoleImageInfoForDockerInspectFallback() {
        ImageResolver.ConsoleImageInfo info = ImageResolver.parseConsoleImageInfo(
                Arrays.asList("#16 naming to registry.example.com/myproject/my/nested/image:1.2.3 done"));
        assertEquals("registry.example.com/myproject/my/nested/image:1.2.3", info.imageName);
        assertNull(info.imageDigest);
    }

    @Test
    void returnsNullWhenConsoleOutputIsIncomplete() {
        assertNull(ImageResolver.parseConsoleLines(null));
        assertNull(ImageResolver.parseConsoleLines(
                Arrays.asList("#10 naming to registry.example.com/library/ubuntu:22.04 done")));
        assertNull(ImageResolver.parseConsoleLines(Arrays.asList(
                "12345: digest: sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa size: 100")));
    }

    @Test
    void doesNotUseAnotherBuildkitStepDigestForTheLastImage() {
        String firstDigest = "sha256:" + "a".repeat(64);
        String secondDigest = "sha256:" + "b".repeat(64);
        var image = ImageResolver.parseConsoleLines(Arrays.asList(
                "#10 writing image " + firstDigest + " done",
                "#12 writing image " + secondDigest + " done",
                "#12 naming to registry.example.com/team/second:1 done",
                "#10 naming to registry.example.com/team/first:1 done",
                "#12 writing image " + secondDigest + " done"));
        assertEquals("registry.example.com/team/first:1", image.getImageName());
        assertEquals(firstDigest, image.getImageDigest());
    }

    @Test
    void leavesDigestUnsetWhenLastImageHasNoMatchingBuildkitStep() {
        var info = ImageResolver.parseConsoleImageInfo(Arrays.asList(
                "#10 writing image sha256:aaaa done",
                "#10 naming to registry.example.com/team/first:1 done",
                "#12 naming to registry.example.com/team/second:1 done"));
        assertEquals("registry.example.com/team/second:1", info.imageName);
        assertNull(info.imageDigest);
    }

    @Test
    void parsesBareWritingImageBeforeName() {
        String digest = "sha256:" + "a".repeat(64);
        var image = ImageResolver.parseConsoleLines(Arrays.asList(
                "writing image " + digest + " done", "#16 naming to registry.example.com/team/app:1 done"));
        assertEquals(digest, image.getImageDigest());
    }

    @Test
    void doesNotReuseStepDigestAcrossBuilds() {
        String digest = "sha256:" + "a".repeat(64);
        var info = ImageResolver.parseConsoleImageInfo(Arrays.asList(
                "#16 writing image " + digest + " done",
                "#16 naming to registry.example.com/team/first:1 done",
                "#16 naming to registry.example.com/team/second:1 done"));
        assertEquals("registry.example.com/team/second:1", info.imageName);
        assertNull(info.imageDigest);
    }

    @Test
    void doesNotReuseLegacyDigestFromEarlierCommand() {
        String digest = "sha256:" + "a".repeat(64);
        var info = ImageResolver.parseConsoleImageInfo(Arrays.asList(
                "12345: digest: " + digest + " size: 100",
                "#16 naming to registry.example.com/team/app:1 done"));
        assertNull(info.imageDigest);
    }

    @Test
    void clearsUnmatchedDigestAtNewBuildBoundary() {
        String digest = "sha256:" + "a".repeat(64);
        var info = ImageResolver.parseConsoleImageInfo(Arrays.asList(
                "#16 writing image " + digest + " done",
                "#0 building with default instance using docker driver",
                "#16 naming to registry.example.com/team/app:1 done"));
        assertNull(info.imageDigest);
    }

    @Test
    void parsesDockerInspectJsonArray() {
        String output =
                "[\"registry.example.com:8443/team/app@sha256:abc\"," + "\"mirror.example.com/team/app@sha256:def\"]";
        assertEquals(
                "sha256:abc",
                ImageResolver.parseDockerInspectRepoDigests(output, "registry.example.com:8443/team/app:1.0"));
    }

    @Test
    void parsesDockerInspectGoTemplateOutput() {
        String output = "[registry.example.com:8443/team/app@sha256:abc mirror.example.com/team/app@sha256:def]";
        assertEquals(
                "sha256:def", ImageResolver.parseDockerInspectRepoDigests(output, "mirror.example.com/team/app:1.0"));
    }

    @Test
    void explicitDigestBypassesDockerInspectAndOverridesEmbeddedDigest() throws Exception {
        String digest = "sha256:dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
        ImageResolver resolver = new ImageResolver();
        ExecutableImage image = resolver.resolve("registry.example.com:8443/team/app:1.0", digest, null, null, null);
        assertEquals("registry.example.com:8443", image.getRegistry());
        assertEquals("team", image.getProject());
        assertEquals("app", image.getRepository());
        assertEquals("1.0", image.getTag());
        assertEquals(digest, image.getImageDigest());

        ExecutableImage overridden = resolver.resolve(
                "registry.example.com:8443/team/app@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                digest,
                null,
                null,
                null);
        assertEquals("registry.example.com:8443/team/app", overridden.getImageName());
        assertEquals(digest, overridden.getImageDigest());
    }

    @Test
    void rejectsMalformedExplicitDigest() {
        ImageResolver resolver = new ImageResolver();
        assertThrows(
                ImageInfoExtractionException.class,
                () -> resolver.resolve("registry.example.com/team/app:1.0", "sha256:abc", null, null, null));
        assertThrows(
                ImageInfoExtractionException.class,
                () -> resolver.resolve("registry.example.com/team/app:1.0", "md5:abc", null, null, null));
    }

    @Test
    void rejectsEmptyOrNonMatchingRepoDigests() {
        assertThrows(
                HarborException.class,
                () -> ImageResolver.parseDockerInspectRepoDigests("", "registry.example.com/team/app:1.0"));
        assertThrows(
                HarborException.class,
                () -> ImageResolver.parseDockerInspectRepoDigests(
                        "[other.example.com/team/app@sha256:abc]", "registry.example.com/team/app:1.0"));
    }
}
