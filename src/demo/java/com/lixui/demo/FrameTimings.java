package com.lixui.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Locale;

/** Separate GPU intervals and host call durations for a scripted run. */
final class FrameTimings {
    private static final Logger LOGGER = LoggerFactory.getLogger(FrameTimings.class);
    private final long[] gpu;
    private final long[] wait;
    private final long[] acquire;
    private final long[] present;
    private final long[] update;
    private final long[] render;
    private int index = -1;
    private final StressFrame event = new StressFrame();
    private boolean pipelined;

    FrameTimings(int frames) {
        gpu = new long[frames];
        wait = new long[frames];
        acquire = new long[frames];
        present = new long[frames];
        update = new long[frames];
        render = new long[frames];
    }

    int frames() {
        return gpu.length;
    }

    void setPipelined(boolean enabled) {
        pipelined = enabled;
    }

    void begin(int frame) {
        index = frame;
        if (frame >= 0 && event.isEnabled()) {
            event.begin();
        }
    }

    void end() {
        if (event.isEnabled()) {
            event.finish(index, wait[index], acquire[index], present[index]);
        }
    }

    int index() {
        return index;
    }

    void gpu(int frame, long nanos) {
        gpu[frame] = nanos;
    }

    void waited(long nanos) {
        wait[index] = nanos;
    }

    void acquired(long nanos) {
        acquire[index] = nanos;
    }

    void presented(long nanos) {
        present[index] = nanos;
    }

    void updated(long nanos) {
        update[index] = nanos;
    }

    void rendered(long nanos) {
        render[index] = nanos;
    }

    void report(boolean vulkan, int slowest) {
        log("update", update, slowest);
        log("layout + render", render, slowest);
        log("GPU", gpu, slowest);
        log(vulkan ? "slot fence" : pipelined ? "query readback" : "glFinish", wait, slowest);
        if (vulkan) {
            log("acquire", acquire, slowest);
        }
        log(vulkan ? "present" : "swap", present, slowest);
    }

    private static void log(String label, long[] samples, int slowest) {
        long peakFrame = samples[slowest];
        Arrays.sort(samples);
        LOGGER.info(String.format(Locale.ROOT, "%s mean=%.3f p99=%.3f max=%.3f ms, at slowest frame #%d=%.3f ms",
                label, Arrays.stream(samples).average().orElseThrow() / 1e6,
                samples[(samples.length * 99 - 1) / 100] / 1e6, samples[samples.length - 1] / 1e6,
                slowest, peakFrame / 1e6));
    }
}
