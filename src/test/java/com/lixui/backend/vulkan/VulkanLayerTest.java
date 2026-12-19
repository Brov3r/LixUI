package com.lixui.backend.vulkan;

import com.lixui.backend.ContourScenario;
import com.lixui.backend.GradientScenario;
import com.lixui.backend.HostTextureScenario;
import com.lixui.backend.MaskScenario;
import com.lixui.backend.MipmapScenario;
import com.lixui.backend.opengl.OpenGlLayer;
import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.GradientStop;
import com.lixui.graphics.Paint;
import com.lixui.input.InputState;
import com.lixui.render.ImageData;
import com.lixui.render.Antialiasing;
import com.lixui.render.RenderManager;
import com.lixui.render.Texture;
import com.lixui.render.TextureFilter;
import com.lixui.render.Viewport;
import com.lixui.text.Font;
import com.lixui.text.SystemFonts;
import com.lixui.widget.WidgetManager;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanLayerTest {
    private static final int SIZE = 64;
    private static final int PIXELS = SIZE * SIZE;

    @Test
    void reusesHostImageViewAfterClosingTheWidgetsAndTheirLayer() {
        try (Host host = new Host()) {
            Image image = host.createImage(VK10.VK_FORMAT_R8G8B8A8_UNORM,
                    VK10.VK_IMAGE_USAGE_SAMPLED_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT,
                    VK10.VK_IMAGE_ASPECT_COLOR_BIT);
            try {
                for (int pass = 0; pass < 2; pass++) {
                    try (VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                            host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT);
                            WidgetManager ui = new WidgetManager(new InputState(), layer)) {
                        ui.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
                        Texture texture = layer.backend().wrapTexture(image.view(), SIZE, SIZE);
                        HostTextureScenario.attach(ui, texture);
                        host.begin();
                        if (pass == 0) {
                            host.prepareRedTexture(image);
                        }
                        layer.beginFrame(host.command);
                        ui.render();
                        layer.endFrame();
                        host.beginPass(host.clearPass);
                        layer.composite(host.command);
                        VK10.vkCmdEndRenderPass(host.command);
                        host.readBack();
                        host.assertPixel(16, 16, 255, 0, 0);
                        host.assertPixel(48, 16, 255, 0, 0);
                        if (pass == 0) {
                            layer.destroyTexture(texture);
                        }
                    }
                }
            } finally {
                host.destroyImage(image);
            }
        }
    }

    @Test
    void rejectsTexturesFromAnotherBackendAndKeepsRepeatedDestroyHarmless() {
        try (Host host = new Host();
                VulkanLayer first = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT);
                VulkanLayer second = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            Texture texture = first.createTexture(new ImageData(1, 1,
                    new byte[]{(byte) 255, (byte) 255, (byte) 255, (byte) 255}));
            assertThrows(IllegalArgumentException.class, () -> second.destroyTexture(texture));
            first.destroyTexture(texture);
            first.destroyTexture(texture);
        }
    }

    @Test
    void clearsBatchDiagnosticsWhenTheNextDrawListIsEmpty() throws ReflectiveOperationException {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            host.begin();
            layer.beginFrame(host.command);
            renderer.begin();
            renderer.rect(new Rect(0, 0, 16, 16), Color.WHITE);
            renderer.end();
            layer.endFrame();
            host.beginPass(host.clearPass);
            layer.composite(host.command);
            VK10.vkCmdEndRenderPass(host.command);
            host.readBack();
            assertEquals(2, layer.drawCallCount());

            host.begin();
            layer.beginFrame(host.command);
            renderer.begin();
            renderer.end();
            layer.endFrame();
            host.readBack();
            assertEquals(0, layer.drawCallCount());
            assertTrue(batches(layer).isEmpty());
        }
    }

    @Test
    void ignoresDrawListsThatEmitNoGeometry() {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            host.begin();
            layer.beginFrame(host.command);
            renderer.begin();
            renderer.pushMaskRect(new Rect(0, 0, 0, 0));
            renderer.popMask();
            renderer.end();
            layer.endFrame();
            host.beginPass(host.clearPass);
            layer.composite(host.command);
            VK10.vkCmdEndRenderPass(host.command);
            host.readBack();
            assertEquals(0, layer.drawCallCount());
            host.assertPixel(5, 5, 0, 0, 255);
        }
    }

    @Test
    void evaluatesTransformedGradientMeshesAtEachFragment() {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            drawMasks(host, layer, renderer, GradientScenario::draw);
            GradientScenario.verify(host::assertPixel);
            drawMasks(host, layer, renderer, ContourScenario::draw);
            ContourScenario.verify(host::assertPixel);
        }
    }

    @Test
    void rejectsFreedMaskDescriptorsBeforeRecordingDraws() {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            Texture texture = renderer.createTexture(new ImageData(1, 1, new byte[]{0, 0, 0, -1}));
            renderer.destroyTexture(texture);
            host.begin();
            layer.beginFrame(host.command);
            renderer.begin();
            renderer.pushMaskTexture(texture, renderer.viewport());
            renderer.rect(renderer.viewport(), Color.WHITE);
            renderer.popMask();
            assertThrows(IllegalArgumentException.class, renderer::end);
            layer.endFrame();
            host.beginPass(host.clearPass);
            VK10.vkCmdEndRenderPass(host.command);
            host.readBack();
            host.assertPixel(32, 32, 0, 0, 255);
        }
    }

    @Test
    void rendersEmptyMixedAndDeepMasksWithoutChangingHostStencil() {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            drawMasks(host, layer, renderer, MaskScenario::empty);
            host.assertPixel(32, 32, 0, 0, 0);
            drawMasks(host, layer, renderer, MaskScenario::mixed);
            MaskScenario.verifyMixed(host::assertPixel);
            drawMasks(host, layer, renderer, MaskScenario::deep);
            MaskScenario.verifyDeep(host::assertPixel);
            host.begin();
            layer.beginFrame(host.command);
            layer.draw(MaskScenario.overlapping());
            readMasks(host, layer);
            MaskScenario.verifyOverlapping(host::assertPixel);
        }
    }

    @Test
    void resolvesMultisampleStencilEdgesAndSwitchesAnalyticCoverage() {
        try (Host host = new Host()) {
            for (int request : new int[]{2, 4, 8}) {
                try (VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, 1, request)) {
                    assertTrue(layer.samples() <= request && Integer.bitCount(layer.samples()) == 1);
                    RenderManager renderer = new RenderManager(layer);
                    renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
                    Rect screen = new Rect(0, 0, SIZE, SIZE);
                    drawMasks(host, layer, renderer, r -> {
                        r.rect(screen, Color.BLACK);
                        r.pushMaskEllipse(new Point(32, 32), 22, 22);
                        r.rect(screen, Color.WHITE);
                        r.popMask();
                    });
                    int partial = 0;
                    for (int i = 0; i < SIZE * SIZE; i++) {
                        int red = Byte.toUnsignedInt(host.pixels.get(i * 4));
                        if (red > 0 && red < 255) {
                            partial++;
                        }
                    }
                    assertEquals(layer.samples() > 1, partial > 0);
                    Consumer<RenderManager> stripe = r -> {
                        r.rect(screen, Color.BLACK);
                        r.rect(new Rect(8.25f, 4, 20, 40), Color.WHITE);
                    };
                    drawMasks(host, layer, renderer, stripe);
                    host.assertPixel(8, 8, 191, 191, 191);
                    renderer.setAntialiasing(Antialiasing.OFF);
                    drawMasks(host, layer, renderer, stripe);
                    host.assertPixel(8, 8, 255, 255, 255);
                }
            }
        }
    }

    @Test
    void matchesOpenGlContourCoverageAcrossTheWholeFramebuffer() {
        compareFramebuffers(ContourScenario::draw);
    }

    @Test
    void nestedRestoreKeepsTheParentAndItsUncoveredPixels() {
        ByteBuffer pixels = compareFramebuffers(renderer -> {
            Rect screen = new Rect(0, 0, SIZE, SIZE);
            renderer.rect(screen, Color.BLACK);
            renderer.pushMaskRect(new Rect(8, 0, 48, SIZE));
            renderer.pushMaskRect(new Rect(0, 0, 48, SIZE));
            renderer.pushMaskRect(new Rect(16, 0, 16, SIZE));
            renderer.rect(screen, Color.WHITE);
            renderer.popMask();
            renderer.popMask();
            renderer.rect(new Rect(0, 32, SIZE, 32), Color.WHITE);
            renderer.popMask();
        });
        for (int x = 0; x < SIZE; x++) {
            assertEquals(x >= 8 && x < 56 ? -1 : 0, pixels.get((16 * SIZE + x) * 4));
            assertEquals(x >= 16 && x < 32 ? -1 : 0, pixels.get((48 * SIZE + x) * 4));
        }
    }

    @Test
    void rotatingCircularStrokeKeepsItsPivotAndPaint() {
        // Compare geometry at pixel centers: the two APIs can mirror the 4x MSAA sample pattern.
        ByteBuffer pixels = compareFramebuffers(1, renderer -> {
            renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.BLACK);
            Point center = new Point(32, 32);
            float quarter = (float) Math.PI / 2;
            renderer.strokeArc(center, 20, 20, 0, quarter, 6, Paint.solid(Color.WHITE));
            renderer.strokeArc(center, 20, 20, 2 * quarter, quarter, 6, Paint.solid(Color.WHITE));
        });
        for (int i = 0; i < PIXELS; i++) {
            assertEquals(pixels.get(i * 4), pixels.get((PIXELS - 1 - i) * 4));
        }
        assertEquals(-1, pixels.get(((SIZE - 1 - 46) * SIZE + 46) * 4));
    }

    @Test
    void blurUsesPremultipliedSamplesAndViewportCoordinatesAndShadowFallsOff() {
        byte[] source = new byte[PIXELS * 4];
        for (int i = 0; i < PIXELS; i++) {
            boolean opaque = i % SIZE >= 24;
            source[i * 4 + (opaque ? 0 : 1)] = -1;
            source[i * 4 + 3] = (byte) (opaque ? 255 : 0);
        }
        ByteBuffer pixels = compareFramebuffers(renderer -> {
            Texture scene = renderer.createTexture(new ImageData(SIZE, SIZE, source));
            renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.BLACK);
            renderer.pushClip(new Rect(0, 0, SIZE, 16));
            renderer.gaussianBlur(scene, new Rect(0, 0, SIZE, SIZE), 1);
            renderer.popClip();
            renderer.withTransform(Transform.translation(18, 19),
                    () -> renderer.backgroundBlur(scene, new Rect(0, 0, 39, 12), 4, 1));
            renderer.softShadow(new Rect(24, 42, 16, 16), 3, 2, Color.WHITE);
            renderer.rect(new Rect(30, 48, 4, 4), Color.BLACK);
        });
        for (int y : new int[]{8, 24}) {
            int offset = ((SIZE - 1 - y) * SIZE + 23) * 4;
            assertEquals(77, Byte.toUnsignedInt(pixels.get(offset)), 2);
            assertEquals(0, pixels.get(offset + 1));
            assertEquals(178, Byte.toUnsignedInt(pixels.get(offset + 4)), 2);
        }
        int row = (SIZE - 1 - 50) * SIZE;
        assertEquals(0, pixels.get((row + 16) * 4));
        assertEquals(102, Byte.toUnsignedInt(pixels.get((row + 23) * 4)), 2);
        assertEquals(255, Byte.toUnsignedInt(pixels.get((row + 29) * 4)), 2);
        assertEquals(0, pixels.get((row + 32) * 4));
    }

    @Test
    void largeStrokeLeavesCenterTransparentAndCoversCornerJoins() {
        ByteBuffer pixels = compareFramebuffers(renderer -> {
            renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.BLACK);
            renderer.strokeRoundedRect(new Rect(6, 6, 160, 140), 9, 4, Paint.solid(Color.WHITE));
        });
        for (int i = 16; i < SIZE; i++) {
            assertEquals(255, Byte.toUnsignedInt(pixels.get(((SIZE - i - 1) * SIZE + 6) * 4)));
            assertEquals(255, Byte.toUnsignedInt(pixels.get(((SIZE - 7) * SIZE + i) * 4)));
        }
        assertEquals(0, pixels.get((32 * SIZE + 32) * 4));
    }

    @Test
    void instancedShapesAndTextMatchSeparateDraws() {
        var data = SystemFonts.findDefault().orElseThrow();
        ByteBuffer pixels = compareFramebuffers(renderer -> {
            renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.BLACK);
            Font font = renderer.createFont(data, 10, new int[]{'A'});
            for (int i = 0; i < 4; i++) {
                renderer.roundedRect(new Rect(2, 2 + i * 10, 26, 8), i, Color.WHITE);
            }
            renderer.text(font, "AAAA", 1, 45, Color.WHITE);
            for (int i = 0; i < 4; i++) {
                renderer.pushClip(new Rect(32, i * 10, 32, 12));
                renderer.roundedRect(new Rect(34, 2 + i * 10, 26, 8), i, Color.WHITE);
                renderer.popClip();
            }
            for (int i = 0; i < 4; i++) {
                renderer.pushClip(new Rect(32, 40 + i, 32, 20));
                renderer.text(font, "A", 33 + i * (font.advance('A') + font.kerning('A', 'A')), 45, Color.WHITE);
                renderer.popClip();
            }
        });
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE / 2; x++) {
                int offset = (y * SIZE + x) * 4;
                assertEquals(pixels.get(offset + SIZE * 2), pixels.get(offset), "Pixel " + x + "," + y);
            }
        }
    }

    @Test
    void sixStopGradientMatchesCpuAcrossHardTransitionsAndSharedOpacity() {
        Paint paint = Paint.linear(new Point(0, 0), new Point(SIZE, 0),
                new GradientStop(0, Color.hex("#1790B3")), new GradientStop(0.23f, Color.hex("#E0A080")),
                new GradientStop(0.5f, Color.WHITE), new GradientStop(0.5f, Color.BLACK),
                new GradientStop(0.84f, Color.hex("#274F53")), new GradientStop(1, Color.hex("#782481")));
        Rect bounds = new Rect(0, 0, SIZE, SIZE);
        var image = compareFramebuffers(renderer -> {
            renderer.rect(bounds, Color.BLACK);
            renderer.withOpacity(0.6f, () -> renderer.fillRect(bounds, paint));
        });
        for (int x = 0; x < SIZE; x++) {
            Color expected = paint.colorAt(new Point(x + 0.5f, 32));
            int offset = (32 * SIZE + x) * 4;
            assertEquals(expected.r() * 153, Byte.toUnsignedInt(image.get(offset)), 2);
            assertEquals(expected.g() * 153, Byte.toUnsignedInt(image.get(offset + 1)), 2);
            assertEquals(expected.b() * 153, Byte.toUnsignedInt(image.get(offset + 2)), 2);
        }
    }

    @Test
    void overlappingSiblingMasksResetAfterStencilExhaustionAndBeforeUnmaskedDraws() {
        var image = compareFramebuffers(renderer -> {
            renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.BLACK);
            for (int i = 0; i < 130; i++) {
                renderer.pushMaskRect(new Rect(i % 2 == 0 ? 0 : 20, 0, 40, SIZE));
                renderer.pushMaskRect(new Rect(0, 10, SIZE, 44));
                renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.hex(i % 2 == 0 ? "#FF0000" : "#00FF00"));
                renderer.popMask();
                renderer.popMask();
            }
            renderer.rect(new Rect(30, 0, 4, SIZE), Color.WHITE);
        });
        int row = SIZE * 32 * 4;
        assertEquals(255, Byte.toUnsignedInt(image.get(row + 10 * 4)));
        assertEquals(0, Byte.toUnsignedInt(image.get(row + 10 * 4 + 1)));
        assertEquals(255, Byte.toUnsignedInt(image.get(row + 24 * 4 + 1)));
        assertEquals(255, Byte.toUnsignedInt(image.get(row + 32 * 4 + 2)));
        assertEquals(0, Byte.toUnsignedInt(image.get(24 * 4 + 1)));
    }

    @Test
    void opaqueBackgroundAloneStillCompositesAfterFoldingIntoClear() {
        var image = compareFramebuffers(renderer ->
                renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.hex("#34A074")));
        assertEquals(0x34, Byte.toUnsignedInt(image.get(0)));
        assertEquals(0xA0, Byte.toUnsignedInt(image.get(1)));
        assertEquals(0x74, Byte.toUnsignedInt(image.get(2)));
    }

    @Test
    void distanceFieldMatchesBothBackendsAndTheOriginalOutline() {
        var data = SystemFonts.findDefault().orElseThrow();
        ByteBuffer pixels = compareFramebuffers(renderer -> {
            renderer.setScaleAwareRasterization(true);
            renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.BLACK);
            Font small = renderer.createFont(data, 12, new int[]{'F'});
            Font large = renderer.createFont(data, 48, new int[]{'F'});
            renderer.withTransform(Transform.scaling(4, 4), () -> renderer.text(small, "F", 1, 1, Color.WHITE));
            renderer.text(large, "F", 36, 4, Color.WHITE);
        });
        int ink = 0;
        int error = 0;
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE / 2; x++) {
                int offset = (y * SIZE + x) * 4;
                int field = Byte.toUnsignedInt(pixels.get(offset));
                int bitmap = Byte.toUnsignedInt(pixels.get(offset + SIZE * 2));
                ink += bitmap;
                error += Math.abs(field - bitmap);
            }
        }
        assertTrue(ink > 10000 && error < ink / 8, "Absolute coverage error: " + error + " / " + ink);
    }

    @Test
    void scaledGlyphAndSvgMatchNativeSizeAndBothBackends() {
        var data = SystemFonts.findDefault().orElseThrow();
        ByteBuffer pixels = compareFramebuffers(renderer -> {
            renderer.setScaleAwareRasterization(true);
            renderer.rect(new Rect(0, 0, SIZE, SIZE), Color.BLACK);
            Font small = renderer.createFont(data, 12, new int[]{'A'});
            Font large = renderer.createFont(data, 24, new int[]{'A'});
            String path = "/assets/icons/arrow-right-04.svg";
            ImageData icon = ImageData.fromResource(path, 12, 12);
            ImageData reference = ImageData.fromResource(path, 24, 24);
            icon.whiten();
            reference.whiten();
            Texture smallIcon = renderer.createTexture(icon);
            Texture largeIcon = renderer.createTexture(reference);
            renderer.withTransform(Transform.scaling(2, 2), () -> {
                renderer.text(small, "A", 2, 1, Color.WHITE);
                renderer.image(smallIcon, new Rect(2, 17, 12, 12));
            });
            renderer.text(large, "A", 36, 2, Color.WHITE);
            renderer.image(largeIcon, new Rect(36, 34, 24, 24));
        });
        int[] visible = new int[2];
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE / 2; x++) {
                int offset = (y * SIZE + x) * 4;
                int scaled = Byte.toUnsignedInt(pixels.get(offset));
                int nativeSize = Byte.toUnsignedInt(pixels.get(offset + SIZE * 2));
                assertTrue(Math.abs(scaled - nativeSize) <= 2, "Native size mismatch at " + x + "," + y);
                if (scaled > 64) {
                    visible[y / 32]++;
                }
            }
        }
        assertTrue(visible[0] > 10 && visible[1] > 10);
    }

    private static ByteBuffer compareFramebuffers(Consumer<RenderManager> scene) {
        return compareFramebuffers(4, scene);
    }

    private static ByteBuffer compareFramebuffers(int samples, Consumer<RenderManager> scene) {
        ByteBuffer pixels = readOpenGl(samples, scene);
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, 1, samples)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            drawMasks(host, layer, renderer, scene);
            int maxError = 0;
            StringBuilder differences = new StringBuilder();
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE * 4; x++) {
                    int gl = Byte.toUnsignedInt(pixels.get((SIZE - 1 - y) * SIZE * 4 + x));
                    int vk = Byte.toUnsignedInt(host.pixels.get(y * SIZE * 4 + x));
                    maxError = Math.max(maxError, Math.abs(gl - vk));
                    if (Math.abs(gl - vk) > 2 && differences.length() < 500) {
                        differences.append(" (").append(x / 4).append(',').append(y).append(") channel ")
                                .append(x % 4).append(": GL=").append(gl).append(" VK=").append(vk);
                    }
                }
            }
            assertTrue(maxError <= 2, "Maximum channel difference: " + maxError + differences);
            return pixels;
        }
    }

    private static ByteBuffer readOpenGl(int samples, Consumer<RenderManager> scene) {
        Assumptions.assumeTrue(GLFW.glfwInit());
        long window = 0;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            window = GLFW.glfwCreateWindow(SIZE, SIZE, "Contour comparison", 0, 0);
            Assumptions.assumeTrue(window != 0);
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            try (OpenGlLayer layer = new OpenGlLayer(samples)) {
                RenderManager renderer = new RenderManager(layer);
                renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
                GL11.glClearColor(0, 0, 1, 1);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                renderer.begin();
                scene.accept(renderer);
                renderer.end();
                ByteBuffer pixels = ByteBuffer.allocateDirect(PIXELS * 4);
                GL11.glReadPixels(0, 0, SIZE, SIZE, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
                assertEquals(GL11.GL_NO_ERROR, GL11.glGetError());
                return pixels;
            }
        } finally {
            GL.setCapabilities(null);
            if (window != 0) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
        }
    }

    private static void drawMasks(Host host, VulkanLayer layer, RenderManager renderer,
                                  Consumer<RenderManager> scene) {
        host.begin();
        layer.beginFrame(host.command);
        renderer.begin();
        scene.accept(renderer);
        renderer.end();
        readMasks(host, layer);
    }

    private static void readMasks(Host host, VulkanLayer layer) {
        layer.endFrame();
        host.beginPass(host.clearPass);
        layer.composite(host.command);
        VK10.vkCmdEndRenderPass(host.command);
        host.readBack();
        host.assertDepthStencilPreserved();
    }

    @Test
    void drawsTexturesUploadedTogetherDuringFrameRecording() {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            host.begin();
            layer.beginFrame(host.command);
            renderer.begin();
            Texture red = layer.createTexture(new ImageData(1, 1, new byte[]{-1, 0, 0, -1}));
            Texture green = layer.createTexture(new ImageData(1, 1, new byte[]{0, -1, 0, -1}));
            renderer.image(red, new Rect(0, 0, 32, 32));
            renderer.image(green, new Rect(32, 0, 32, 32));
            renderer.end();
            layer.endFrame();
            host.beginPass(host.clearPass);
            layer.composite(host.command);
            VK10.vkCmdEndRenderPass(host.command);
            host.readBack();
            host.assertPixel(16, 16, 255, 0, 0);
            host.assertPixel(48, 16, 0, 255, 0);
        }
    }

    @Test
    void samplesGeneratedMipLevelsDuringMinification() {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            Texture nearest = MipmapScenario.stripes(renderer, TextureFilter.NEAREST);
            Texture linear = MipmapScenario.stripes(renderer, TextureFilter.LINEAR);
            host.begin();
            layer.beginFrame(host.command);
            renderer.begin();
            MipmapScenario.draw(renderer, nearest, linear);
            renderer.end();
            layer.endFrame();
            host.beginPass(host.clearPass);
            layer.composite(host.command);
            VK10.vkCmdEndRenderPass(host.command);
            host.readBack();
            host.assertPixel(4, 4, 191, 191, 191);
            host.assertPixel(2, 14, 128, 128, 128);
        }
    }

    @Test
    void isolatesUiAttachmentsAndCompositesOverExistingSceneColor() {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            assertThrows(IllegalStateException.class, layer::endFrame);
            assertThrows(IllegalStateException.class, () -> layer.composite(host.command));
            host.begin();
            host.beginPass(host.clearPass);
            VK10.vkCmdEndRenderPass(host.command);

            layer.beginFrame(host.command);
            assertThrows(IllegalStateException.class, () -> layer.beginFrame(host.command));
            renderer.begin();
            renderer.pushMaskRect(new Rect(20, 20, 20, 20));
            renderer.rect(new Rect(0, 0, SIZE, SIZE), new Color(1, 0, 0, 0.5f));
            renderer.popMask();
            renderer.end();
            layer.endFrame();

            host.beginPass(host.loadPass);
            layer.composite(host.command);
            VK10.vkCmdEndRenderPass(host.command);
            host.readBack();
            assertEquals(4, layer.drawCallCount());
            host.assertPixel(25, 25, 128, 0, 127);
            host.assertPixel(10, 10, 0, 0, 255);
            host.assertDepthStencilPreserved();

            // A new physical size must recreate only the private UI target after the prior fence.
            renderer.resize(new Viewport(32, 32, 32, 32));
            host.begin();
            layer.beginFrame(host.command);
            renderer.begin();
            renderer.rect(new Rect(0, 0, 16, 16), Color.WHITE);
            renderer.end();
            layer.endFrame();
            host.beginPass(host.clearPass);
            layer.composite(host.command);
            VK10.vkCmdEndRenderPass(host.command);
            host.readBack();
            host.assertPixel(5, 5, 255, 255, 255);
            host.assertPixel(50, 50, 0, 0, 255);
            host.assertDepthStencilPreserved();
        }
    }

    @Test
    void rendersEveryStopOfAMultiStopRadialGradient() {
        try (Host host = new Host();
                VulkanLayer layer = new VulkanLayer(host.physical, host.device, host.queue, host.family,
                        host.loadPass, VK10.VK_SAMPLE_COUNT_1_BIT)) {
            RenderManager renderer = new RenderManager(layer);
            renderer.resize(new Viewport(SIZE, SIZE, SIZE, SIZE));
            Point center = new Point(32, 32);
            Paint paint = Paint.radial(center, 24,
                    new GradientStop(0, Color.rgb(255, 0, 0)),
                    new GradientStop(1 / 3f, Color.rgb(0, 255, 0)),
                    new GradientStop(2 / 3f, Color.rgb(0, 0, 255)),
                    new GradientStop(1, Color.WHITE));
            host.begin();
            layer.beginFrame(host.command);
            renderer.begin();
            renderer.fillCircle(center, 24, paint);
            renderer.end();
            layer.endFrame();
            host.beginPass(host.loadPass);
            layer.composite(host.command);
            VK10.vkCmdEndRenderPass(host.command);
            host.readBack();

            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    Point point = new Point(x + 0.5f, y + 0.5f);
                    float dx = point.x() - center.x();
                    float dy = point.y() - center.y();
                    if (Math.hypot(dx, dy) <= 20) {
                        host.assertPixel(x, y, paint.colorAt(point), 3);
                    }
                }
            }
        }
    }

    private static List<?> batches(VulkanLayer layer) throws ReflectiveOperationException {
        Field field = VulkanBackend.class.getDeclaredField("batches");
        field.setAccessible(true);
        return (List<?>) field.get(layer.backend());
    }

    private static final class Host implements AutoCloseable {
        private VkInstance instance;
        private VkPhysicalDevice physical;
        private VkDevice device;
        private VkQueue queue;
        private int family;
        private long clearPass;
        private long loadPass;
        private long framebuffer;
        private Image color;
        private Image depth;
        private long pool;
        private VkCommandBuffer command;
        private long buffer;
        private long memory;
        private ByteBuffer pixels;

        private Host() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkApplicationInfo app = VkApplicationInfo.calloc(stack).sType$Default()
                        .apiVersion(VK10.VK_API_VERSION_1_0);
                VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack).sType$Default().pApplicationInfo(app);
                PointerBuffer pointer = stack.mallocPointer(1);
                Assumptions.assumeTrue(VK10.vkCreateInstance(info, null, pointer) == VK10.VK_SUCCESS);
                instance = new VkInstance(pointer.get(0), info);
                IntBuffer count = stack.mallocInt(1);
                check(VK10.vkEnumeratePhysicalDevices(instance, count, null));
                Assumptions.assumeTrue(count.get(0) > 0);
                PointerBuffer devices = stack.mallocPointer(count.get(0));
                check(VK10.vkEnumeratePhysicalDevices(instance, count, devices));
                physical = new VkPhysicalDevice(devices.get(0), instance);
                VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical, count, null);
                VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.malloc(count.get(0), stack);
                VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical, count, families);
                family = -1;
                for (int index = 0; index < families.capacity(); index++) {
                    if ((families.get(index).queueFlags() & VK10.VK_QUEUE_GRAPHICS_BIT) != 0) {
                        family = index;
                        break;
                    }
                }
                Assumptions.assumeTrue(family >= 0);
                VkFormatProperties format = VkFormatProperties.malloc(stack);
                VK10.vkGetPhysicalDeviceFormatProperties(physical, VK10.VK_FORMAT_D32_SFLOAT_S8_UINT, format);
                Assumptions.assumeTrue((format.optimalTilingFeatures()
                        & VK10.VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) != 0);
                VkDeviceQueueCreateInfo.Buffer queues = VkDeviceQueueCreateInfo.calloc(1, stack);
                queues.get(0).sType$Default().queueFamilyIndex(family).pQueuePriorities(stack.floats(1));
                VkDeviceCreateInfo deviceInfo = VkDeviceCreateInfo.calloc(stack).sType$Default()
                        .pQueueCreateInfos(queues);
                check(VK10.vkCreateDevice(physical, deviceInfo, null, pointer));
                device = new VkDevice(pointer.get(0), physical, deviceInfo);
                VK10.vkGetDeviceQueue(device, family, 0, pointer);
                queue = new VkQueue(pointer.get(0), device);
                clearPass = createPass(false);
                loadPass = createPass(true);
                color = createImage(VK10.VK_FORMAT_R8G8B8A8_UNORM, VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
                        VK10.VK_IMAGE_ASPECT_COLOR_BIT);
                depth = createImage(VK10.VK_FORMAT_D32_SFLOAT_S8_UINT,
                        VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,
                        VK10.VK_IMAGE_ASPECT_DEPTH_BIT | VK10.VK_IMAGE_ASPECT_STENCIL_BIT);
                LongBuffer result = stack.mallocLong(1);
                VkFramebufferCreateInfo fb = VkFramebufferCreateInfo.calloc(stack).sType$Default()
                        .renderPass(clearPass).pAttachments(stack.longs(color.view(), depth.view()))
                        .width(SIZE).height(SIZE).layers(1);
                check(VK10.vkCreateFramebuffer(device, fb, null, result));
                framebuffer = result.get(0);
                VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                        .queueFamilyIndex(family).flags(VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
                check(VK10.vkCreateCommandPool(device, poolInfo, null, result));
                pool = result.get(0);
                VkCommandBufferAllocateInfo allocate = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                        .commandPool(pool).commandBufferCount(1).level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY);
                check(VK10.vkAllocateCommandBuffers(device, allocate, pointer));
                command = new VkCommandBuffer(pointer.get(0), device);
                VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
                        .size(PIXELS * 9L).usage(VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT);
                check(VK10.vkCreateBuffer(device, bufferInfo, null, result));
                buffer = result.get(0);
                VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
                VK10.vkGetBufferMemoryRequirements(device, buffer, requirements);
                memory = allocateMemory(requirements,
                        VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
                check(VK10.vkBindBufferMemory(device, buffer, memory, 0));
                check(VK10.vkMapMemory(device, memory, 0, PIXELS * 9L, 0, pointer));
                pixels = MemoryUtil.memByteBuffer(pointer.get(0), PIXELS * 9);
            } catch (RuntimeException | Error exception) {
                close();
                throw exception;
            }
        }

        private void begin() {
            check(VK10.vkResetCommandBuffer(command, 0));
            try (MemoryStack stack = MemoryStack.stackPush()) {
                check(VK10.vkBeginCommandBuffer(command, VkCommandBufferBeginInfo.calloc(stack).sType$Default()));
            }
        }

        private void prepareRedTexture(Image image) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
                        .image(image.image()).srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .oldLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                        .dstAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT);
                var range = barrier.subresourceRange().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .levelCount(1).layerCount(1);
                VK10.vkCmdPipelineBarrier(command, VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
                VkClearColorValue red = VkClearColorValue.calloc(stack).float32(0, 1).float32(3, 1);
                VK10.vkCmdClearColorImage(command, image.image(), VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        red, range);
                barrier.oldLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                        .newLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .srcAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK10.VK_ACCESS_SHADER_READ_BIT);
                VK10.vkCmdPipelineBarrier(command, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, null, barrier);
            }
        }

        private void beginPass(long pass) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkClearValue.Buffer clear = VkClearValue.calloc(2, stack);
                clear.get(0).color().float32(2, 1).float32(3, 1);
                clear.get(1).depthStencil().depth(0.25f).stencil(7);
                VkRenderPassBeginInfo info = VkRenderPassBeginInfo.calloc(stack).sType$Default()
                        .renderPass(pass).framebuffer(framebuffer).pClearValues(clear);
                info.renderArea().extent().set(SIZE, SIZE);
                VK10.vkCmdBeginRenderPass(command, info, VK10.VK_SUBPASS_CONTENTS_INLINE);
            }
        }

        private void readBack() {
            copy(color.image(), VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0);
            copy(depth.image(), VK10.VK_IMAGE_ASPECT_STENCIL_BIT, PIXELS * 4L);
            copy(depth.image(), VK10.VK_IMAGE_ASPECT_DEPTH_BIT, PIXELS * 5L);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack).sType$Default()
                        .srcAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK10.VK_ACCESS_HOST_READ_BIT);
                VK10.vkCmdPipelineBarrier(command, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_HOST_BIT, 0, barrier, null, null);
                check(VK10.vkEndCommandBuffer(command));
                VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default()
                        .pCommandBuffers(stack.pointers(command.address()));
                check(VK10.vkQueueSubmit(queue, submit, VK10.VK_NULL_HANDLE));
                check(VK10.vkQueueWaitIdle(queue));
            }
        }

        private void copy(long image, int aspect, long offset) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
                region.get(0).bufferOffset(offset);
                region.get(0).imageSubresource().aspectMask(aspect).layerCount(1);
                region.get(0).imageExtent().set(SIZE, SIZE, 1);
                VK10.vkCmdCopyImageToBuffer(command, image, VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, region);
            }
        }

        private void assertPixel(int x, int y, int red, int green, int blue) {
            int offset = (y * SIZE + x) * 4;
            assertEquals(red, Byte.toUnsignedInt(pixels.get(offset)), 1);
            assertEquals(green, Byte.toUnsignedInt(pixels.get(offset + 1)), 1);
            assertEquals(blue, Byte.toUnsignedInt(pixels.get(offset + 2)), 1);
            assertEquals(255, Byte.toUnsignedInt(pixels.get(offset + 3)));
        }

        private void assertPixel(int x, int y, Color color, int tolerance) {
            int offset = (y * SIZE + x) * 4;
            assertEquals(Math.round(color.r() * 255), Byte.toUnsignedInt(pixels.get(offset)), tolerance);
            assertEquals(Math.round(color.g() * 255), Byte.toUnsignedInt(pixels.get(offset + 1)), tolerance);
            assertEquals(Math.round(color.b() * 255), Byte.toUnsignedInt(pixels.get(offset + 2)), tolerance);
        }

        private void assertDepthStencilPreserved() {
            for (int index = 0; index < PIXELS; index++) {
                assertEquals(7, Byte.toUnsignedInt(pixels.get(PIXELS * 4 + index)));
                assertEquals(0.25f, pixels.getFloat(PIXELS * 5 + index * 4));
            }
        }

        private long createPass(boolean load) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int loadOp = load ? VK10.VK_ATTACHMENT_LOAD_OP_LOAD : VK10.VK_ATTACHMENT_LOAD_OP_CLEAR;
                int initialLayout = load ? VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK10.VK_IMAGE_LAYOUT_UNDEFINED;
                VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(2, stack);
                attachments.get(0).format(VK10.VK_FORMAT_R8G8B8A8_UNORM).samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                        .loadOp(loadOp).storeOp(VK10.VK_ATTACHMENT_STORE_OP_STORE)
                        .initialLayout(initialLayout).finalLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                attachments.get(1).format(VK10.VK_FORMAT_D32_SFLOAT_S8_UINT).samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                        .loadOp(loadOp).storeOp(VK10.VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(loadOp).stencilStoreOp(VK10.VK_ATTACHMENT_STORE_OP_STORE)
                        .initialLayout(initialLayout).finalLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                VkAttachmentReference.Buffer colorRef = VkAttachmentReference.calloc(1, stack);
                colorRef.get(0).attachment(0).layout(VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                VkAttachmentReference depthRef = VkAttachmentReference.calloc(stack).attachment(1)
                        .layout(VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
                VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
                subpass.get(0).pipelineBindPoint(VK10.VK_PIPELINE_BIND_POINT_GRAPHICS)
                        .colorAttachmentCount(1).pColorAttachments(colorRef).pDepthStencilAttachment(depthRef);
                VkSubpassDependency.Buffer dependencies = VkSubpassDependency.calloc(2, stack);
                int stages = VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                        | VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                        | VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
                int access = VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                        | VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
                dependencies.get(0).srcSubpass(VK10.VK_SUBPASS_EXTERNAL).dstSubpass(0)
                        .srcStageMask(VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT).dstStageMask(stages)
                        .srcAccessMask(VK10.VK_ACCESS_MEMORY_WRITE_BIT | VK10.VK_ACCESS_MEMORY_READ_BIT)
                        .dstAccessMask(access | VK10.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                                | VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
                dependencies.get(1).srcSubpass(0).dstSubpass(VK10.VK_SUBPASS_EXTERNAL)
                        .srcStageMask(stages).dstStageMask(VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT)
                        .srcAccessMask(access).dstAccessMask(VK10.VK_ACCESS_MEMORY_READ_BIT
                                | VK10.VK_ACCESS_MEMORY_WRITE_BIT);
                VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack).sType$Default()
                        .pAttachments(attachments).pSubpasses(subpass).pDependencies(dependencies);
                LongBuffer result = stack.mallocLong(1);
                check(VK10.vkCreateRenderPass(device, info, null, result));
                return result.get(0);
            }
        }

        private Image createImage(int format, int usage, int aspect) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
                        .imageType(VK10.VK_IMAGE_TYPE_2D).format(format).mipLevels(1).arrayLayers(1)
                        .samples(VK10.VK_SAMPLE_COUNT_1_BIT).tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
                        .usage(usage | VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
                info.extent().set(SIZE, SIZE, 1);
                LongBuffer result = stack.mallocLong(1);
                check(VK10.vkCreateImage(device, info, null, result));
                long image = result.get(0);
                VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
                VK10.vkGetImageMemoryRequirements(device, image, requirements);
                long imageMemory = allocateMemory(requirements, VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
                check(VK10.vkBindImageMemory(device, image, imageMemory, 0));
                VkImageViewCreateInfo view = VkImageViewCreateInfo.calloc(stack).sType$Default()
                        .image(image).format(format).viewType(VK10.VK_IMAGE_VIEW_TYPE_2D);
                view.subresourceRange().aspectMask(aspect).levelCount(1).layerCount(1);
                check(VK10.vkCreateImageView(device, view, null, result));
                return new Image(image, imageMemory, result.get(0));
            }
        }

        private long allocateMemory(VkMemoryRequirements requirements, int flags) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkPhysicalDeviceMemoryProperties properties = VkPhysicalDeviceMemoryProperties.malloc(stack);
                VK10.vkGetPhysicalDeviceMemoryProperties(physical, properties);
                for (int index = 0; index < properties.memoryTypeCount(); index++) {
                    if ((requirements.memoryTypeBits() & (1 << index)) != 0
                            && (properties.memoryTypes(index).propertyFlags() & flags) == flags) {
                        VkMemoryAllocateInfo info = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                                .allocationSize(requirements.size()).memoryTypeIndex(index);
                        LongBuffer result = stack.mallocLong(1);
                        check(VK10.vkAllocateMemory(device, info, null, result));
                        return result.get(0);
                    }
                }
            }
            throw new IllegalStateException("No compatible test memory type.");
        }

        /**
         * Releases test-owned GPU resources after submitted work completes.
         */
        @Override
        public void close() {
            if (device != null) {
                VK10.vkDeviceWaitIdle(device);
                if (pixels != null) {
                    VK10.vkUnmapMemory(device, memory);
                }
                VK10.vkDestroyBuffer(device, buffer, null);
                VK10.vkFreeMemory(device, memory, null);
                VK10.vkDestroyCommandPool(device, pool, null);
                VK10.vkDestroyFramebuffer(device, framebuffer, null);
                destroyImage(color);
                destroyImage(depth);
                VK10.vkDestroyRenderPass(device, clearPass, null);
                VK10.vkDestroyRenderPass(device, loadPass, null);
                VK10.vkDestroyDevice(device, null);
            }
            if (instance != null) {
                VK10.vkDestroyInstance(instance, null);
            }
        }

        private void destroyImage(Image image) {
            if (image != null) {
                VK10.vkDestroyImageView(device, image.view(), null);
                VK10.vkDestroyImage(device, image.image(), null);
                VK10.vkFreeMemory(device, image.memory(), null);
            }
        }

        private static void check(int result) {
            assertEquals(VK10.VK_SUCCESS, result);
        }
    }

    private record Image(long image, long memory, long view) {
    }
}
