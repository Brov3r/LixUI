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

import java.lang.management.BufferPoolMXBean;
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
     * @param args optional {@code --show}, {@code --vulkan}, {@code --pipeline} for asynchronous
     *             OpenGL queries, {@code --warmup=N}, {@code --frames=N}, {@code --size=WIDTHxHEIGHT},
     *             {@code --widgets=N}, {@code --samples=1|2|4|8}, {@code --present=fifo|mailbox|immediate}
     *             and {@code --in-flight=1|2}
     * @throws IllegalArgumentException if an argument is unknown or a frame count is invalid
     * @throws IllegalStateException if graphics initialization or frame submission fails
     */
    public static void main(String[] args) {
        boolean vulkan = false;
        boolean show = false;
        boolean pipeline = false;
        int warmup = 120;
        int frames = 240;
        int samples = 4;
        int widgets = 19_000;
        int width = 0;
        int height = 0;
        for (String arg : args) {
            if (arg.equals("--vulkan")) {
                vulkan = true;
            } else if (arg.equals("--show")) {
                show = true;
            } else if (arg.equals("--pipeline")) {
                pipeline = true;
            } else if (arg.startsWith("--samples=")) {
                samples = Integer.parseInt(arg.substring(10));
            } else if (arg.startsWith("--widgets=")) {
                widgets = Integer.parseInt(arg.substring(10));
            } else if (arg.startsWith("--size=")) {
                String[] size = arg.substring(7).split("x", -1);
                if (size.length != 2) {
                    throw new IllegalArgumentException("Expected --size=WIDTHxHEIGHT.");
                }
                width = Integer.parseInt(size[0]);
                height = Integer.parseInt(size[1]);
                if (width < 1 || height < 1 || width > 8192 || height > 8192) {
                    throw new IllegalArgumentException("Window dimensions must be in 1..8192.");
                }
            } else if (arg.startsWith("--present=") || arg.startsWith("--in-flight=")) {
                continue;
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
        if (widgets < 19 || widgets > 100_000 || samples < 1 || samples > 8 || Integer.bitCount(samples) != 1) {
            throw new IllegalArgumentException("Expected 19..100000 widgets and 1, 2, 4 or 8 samples.");
        }
        LOGGER.info("Stress pid={}, widgets={}, requested UI samples={}",
                ProcessHandle.current().pid(), widgets, samples);
        InputState input = new InputState();
        int api = vulkan ? GLFW.GLFW_NO_API : GLFW.GLFW_OPENGL_API;
        try (DemoWindow window = new DemoWindow("LixUI stress", api, DemoPlacement.CENTERED, width, height);
                GlfwPlatform platform = GlfwPlatform.install(window.handle())) {
            if (show) {
                window.show();
            }
            if (width == 0) {
                GLFW.glfwSetWindowAttrib(window.handle(), GLFW.GLFW_RESIZABLE, GLFW.GLFW_FALSE);
            }
            if (vulkan) {
                try (VulkanRenderer renderer = new VulkanRenderer(window.handle(), input, platform,
                        VulkanOptions.parse(args))) {
                    renderer.scene().enableStress(input, widgets);
                    FrameTimings timings = new FrameTimings(frames);
                    renderer.enableTimings(timings);
                    measure(window, renderer.scene(), renderer::render, warmup, timings, true, renderer::finishTimings);
                }
            } else {
                openGl(window, input, platform, warmup, frames, pipeline, samples, widgets);
            }
        }
    }

    private static void openGl(DemoWindow window, InputState input, GlfwPlatform platform,
                               int warmup, int frames, boolean pipeline, int samples, int widgets) {
        GLFW.glfwMakeContextCurrent(window.handle());
        GL.createCapabilities();
        GLFW.glfwSwapInterval(0);
        LOGGER.info("Renderer: {}", GL11.glGetString(GL11.GL_RENDERER));
        FrameTimings timings = new FrameTimings(frames);
        int[] queries = new int[pipeline ? 3 : 1];
        GL15.glGenQueries(queries);
        timings.setPipelined(pipeline);
        try (OpenGlLayer layer = new OpenGlLayer(samples);
                DemoWidgetScene scene = new DemoWidgetScene(input, layer, platform);
                MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            window.framebufferSize(width, height);
            int w = width.get(0);
            int h = height.get(0);
            window.windowSize(width, height);
            scene.enableStress(input, widgets);
            scene.resize(new Viewport(w, h, width.get(0), height.get(0)));
            measure(window, scene, new BooleanSupplier() {
                private long previous = System.nanoTime();

                /**
                 * Draws one frame and collects a completed GPU sample before reusing its query.
                 *
                 * @return true after presentation
                 */
                @Override
                public boolean getAsBoolean() {
                    long now = System.nanoTime();
                    scene.update((now - previous) / 1e9f);
                    previous = now;
                    int index = timings.index();
                    if (index >= 0) {
                        timings.updated(System.nanoTime() - now);
                    }
                    int query = queries[Math.floorMod(index, queries.length)];
                    long wait = 0;
                    if (pipeline && index >= queries.length) {
                        long start = System.nanoTime();
                        timings.gpu(index - queries.length, GL33.glGetQueryObjectui64(query, GL15.GL_QUERY_RESULT));
                        wait = System.nanoTime() - start;
                    }
                    GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, query);
                    long renderStart = System.nanoTime();
                    GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                    scene.render();
                    GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                    long start = System.nanoTime();
                    if (index >= 0) {
                        timings.rendered(start - renderStart);
                    }
                    if (!pipeline) {
                        GL11.glFinish();
                    }
                    long swap = System.nanoTime();
                    GLFW.glfwSwapBuffers(window.handle());
                    if (index >= 0) {
                        timings.waited(pipeline ? wait : swap - start);
                        timings.presented(System.nanoTime() - swap);
                        if (!pipeline) {
                            timings.gpu(index, GL33.glGetQueryObjectui64(query, GL15.GL_QUERY_RESULT));
                        }
                    }
                    return true;
                }
            }, warmup, timings, false, () -> {
                if (pipeline) {
                    for (int i = Math.max(0, frames - queries.length); i < frames; i++) {
                        timings.gpu(i, GL33.glGetQueryObjectui64(queries[i % queries.length], GL15.GL_QUERY_RESULT));
                    }
                }
            });
        } finally {
            GL15.glDeleteQueries(queries);
            GL.setCapabilities(null);
        }
    }

    private static void measure(DemoWindow window, DemoWidgetScene scene, BooleanSupplier render,
                                int warmup, FrameTimings timings, boolean vulkan, Runnable finish) {
        int frames = timings.frames();
        String api = vulkan ? "Vulkan" : "OpenGL";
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
            if (i == 0 || i > 0 && i % 1000 == 0) {
                memorySnapshot(i);
            }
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
                timings.end();
                if (times[i] > times[slowest]) {
                    slowest = i;
                }
                draws += scene.drawCalls();
            }
        }
        double cpuMs = cpu ? (bean.getCurrentThreadCpuTime() - startCpu) / 1e6 / frames : Double.NaN;
        double bytes = memory == null ? Double.NaN : (memory.getCurrentThreadAllocatedBytes() - startBytes)
                / (double) frames;
        finish.run();
        memorySnapshot(frames);
        timings.report(vulkan, slowest);
        Arrays.sort(times);
        double mean = Arrays.stream(times).average().orElseThrow() / 1e6;
        LOGGER.info(String.format(Locale.ROOT, "%s mean=%.3f ms (%.1f fps), p50=%.3f p95=%.3f p99=%.3f "
                        + "p99.9=%.3f max=%.3f ms, >16.67ms=%d/%d, thread CPU=%.3f ms/frame, "
                        + "heap=%.0f B/frame, draws=%.1f/frame",
                api, mean, 1000 / mean, percentile(times, 50), percentile(times, 95), percentile(times, 99),
                times[(frames * 999 - 1) / 1000] / 1e6, times[frames - 1] / 1e6,
                Arrays.stream(times).filter(t -> t > 16_670_000).count(), frames, cpuMs, bytes,
                draws / (double) frames));
    }

    private static void memorySnapshot(int frame) {
        long direct = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                .filter(pool -> pool.getName().equals("direct")).mapToLong(BufferPoolMXBean::getMemoryUsed).sum();
        long heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        long collections = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(gc -> Math.max(0, gc.getCollectionCount())).sum();
        LOGGER.info("Memory frame={} heapUsed={} B, direct={} B, collections={}", frame, heap, direct, collections);
    }

    private static double percentile(long[] sorted, int percent) {
        return sorted[(sorted.length * percent - 1) / 100] / 1e6;
    }
}
