package com.lixui.demo;

import com.lixui.backend.opengl.OpenGlLayer;
import com.lixui.glfw.GlfwPlatform;
import com.lixui.input.InputState;
import com.lixui.render.Viewport;
import com.sun.management.ThreadMXBean;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.management.ManagementFactory;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Replays the same widget and input sequence against either desktop backend. */
public final class StressDemo {
    private static final Logger LOGGER = LoggerFactory.getLogger(StressDemo.class);

    private StressDemo() {
    }

    /**
     * Measures complete frame intervals, render thread CPU time and Java allocations.
     * The default uses a hidden OpenGL window, 120 warm-up frames and 240 measured frames.
     *
     * @param args optional {@code --show}, {@code --vulkan}, {@code --warmup=N} and {@code --frames=N}
     * @throws IllegalArgumentException if an argument is unknown or a frame count is invalid
     * @throws IllegalStateException if graphics initialization or frame submission fails
     */
    public static void main(String[] args) {
        boolean vulkan = false;
        boolean show = false;
        int warmup = 120;
        int frames = 240;
        for (String arg : args) {
            if (arg.equals("--vulkan")) {
                vulkan = true;
            } else if (arg.equals("--show")) {
                show = true;
            } else if (arg.startsWith("--frames=")) {
                frames = Integer.parseInt(arg.substring(9));
            } else if (arg.startsWith("--warmup=")) {
                warmup = Integer.parseInt(arg.substring(9));
            } else {
                throw new IllegalArgumentException("Unknown option: " + arg);
            }
        }
        if (warmup < 0 || frames < 1 || frames > 1_000_000 || warmup > 1_000_000) {
            throw new IllegalArgumentException("Expected 0..1000000 warm-up and 1..1000000 measured frames.");
        }
        InputState input = new InputState();
        int api = vulkan ? GLFW.GLFW_NO_API : GLFW.GLFW_OPENGL_API;
        try (DemoWindow window = new DemoWindow("LixUI stress", api, DemoPlacement.CENTERED);
                GlfwPlatform platform = GlfwPlatform.install(window.handle())) {
            if (show) {
                window.show();
            }
            GLFW.glfwSetWindowAttrib(window.handle(), GLFW.GLFW_RESIZABLE, GLFW.GLFW_FALSE);
            if (vulkan) {
                try (VulkanRenderer renderer = new VulkanRenderer(window.handle(), input, platform)) {
                    renderer.scene().enableStress(input);
                    FrameTimings timings = new FrameTimings(frames);
                    renderer.enableTimings(timings);
                    measure(window, renderer.scene(), renderer::render, warmup, timings, renderer);
                }
            } else {
                openGl(window, input, platform, warmup, frames);
            }
        }
    }

    private static void openGl(DemoWindow window, InputState input, GlfwPlatform platform,
                               int warmup, int frames) {
        GLFW.glfwMakeContextCurrent(window.handle());
        GL.createCapabilities();
        GLFW.glfwSwapInterval(0);
        LOGGER.info("Renderer: {}", GL11.glGetString(GL11.GL_RENDERER));
        FrameTimings timings = new FrameTimings(frames);
        int query = GL15.glGenQueries();
        try (OpenGlLayer layer = new OpenGlLayer();
                DemoWidgetScene scene = new DemoWidgetScene(input, layer, platform);
                MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            window.framebufferSize(width, height);
            int w = width.get(0);
            int h = height.get(0);
            window.windowSize(width, height);
            scene.enableStress(input);
            scene.resize(new Viewport(w, h, width.get(0), height.get(0)));
            measure(window, scene, new BooleanSupplier() {
                private long previous = System.nanoTime();

                /**
                 * Draws the scene and waits for completion before timing the next frame.
                 *
                 * @return true after presentation
                 */
                @Override
                public boolean getAsBoolean() {
                    long now = System.nanoTime();
                    scene.update((now - previous) / 1e9f);
                    previous = now;
                    GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, query);
                    GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                    scene.render();
                    GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                    long start = System.nanoTime();
                    GL11.glFinish();
                    long swap = System.nanoTime();
                    GLFW.glfwSwapBuffers(window.handle());
                    int index = timings.index();
                    if (index >= 0) {
                        timings.waited(swap - start);
                        timings.presented(System.nanoTime() - swap);
                        timings.gpu(index, GL33.glGetQueryObjectui64(query, GL15.GL_QUERY_RESULT));
                    }
                    return true;
                }
            }, warmup, timings, null);
        } finally {
            GL15.glDeleteQueries(query);
            GL.setCapabilities(null);
        }
    }

    private static void measure(DemoWindow window, DemoWidgetScene scene, BooleanSupplier render,
                                int warmup, FrameTimings timings, VulkanRenderer vulkan) {
        int frames = timings.frames();
        String api = vulkan == null ? "OpenGL" : "Vulkan";
        int slowest = 0;
        var bean = ManagementFactory.getThreadMXBean();
        ThreadMXBean memory = bean instanceof ThreadMXBean mx && mx.isThreadAllocatedMemorySupported()
                && mx.isThreadAllocatedMemoryEnabled() ? mx : null;
        boolean cpu = bean.isCurrentThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled();
        long[] times = new long[frames];
        long draws = 0;
        long startCpu = 0;
        long startBytes = 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            window.framebufferSize(width, height);
            LOGGER.info("{} {}x{}, warmup={}, frames={}", api, width.get(0), height.get(0), warmup, frames);
        }
        for (int i = -warmup; i < frames; i++) {
            if (i == 0) {
                startCpu = cpu ? bean.getCurrentThreadCpuTime() : 0;
                startBytes = memory == null ? 0 : memory.getCurrentThreadAllocatedBytes();
            }
            if (window.shouldClose()) {
                LOGGER.info("Run cancelled before all samples were collected.");
                return;
            }
            timings.begin(i);
            long start = System.nanoTime();
            GLFW.glfwPollEvents();
            if (!render.getAsBoolean()) {
                throw new IllegalStateException("Frame unavailable; keep the window at its initial size.");
            }
            if (i >= 0) {
                times[i] = System.nanoTime() - start;
                if (times[i] > times[slowest]) {
                    slowest = i;
                }
                draws += scene.drawCalls();
            }
        }
        double cpuMs = cpu ? (bean.getCurrentThreadCpuTime() - startCpu) / 1e6 / frames : Double.NaN;
        double bytes = memory == null ? Double.NaN : (memory.getCurrentThreadAllocatedBytes() - startBytes)
                / (double) frames;
        if (vulkan != null) {
            vulkan.finishTimings();
        }
        timings.report(vulkan != null, slowest);
        Arrays.sort(times);
        double mean = Arrays.stream(times).average().orElseThrow() / 1e6;
        LOGGER.info(String.format(Locale.ROOT, "%s mean=%.3f ms (%.1f fps), p50=%.3f p95=%.3f p99=%.3f "
                        + "max=%.3f ms, thread CPU=%.3f ms/frame, heap=%.0f B/frame, draws=%.1f/frame",
                api, mean, 1000 / mean, percentile(times, 50), percentile(times, 95), percentile(times, 99),
                times[frames - 1] / 1e6, cpuMs, bytes, draws / (double) frames));
    }

    private static double percentile(long[] sorted, int percent) {
        return sorted[(sorted.length * percent - 1) / 100] / 1e6;
    }
}
