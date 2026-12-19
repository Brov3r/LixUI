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
    private int index = -1;

    FrameTimings(int frames) {
        gpu = new long[frames];
        wait = new long[frames];
        acquire = new long[frames];
        present = new long[frames];
    }

    int frames() {
        return gpu.length;
    }

    void begin(int frame) {
        index = frame;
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

    void report(boolean vulkan, int slowest) {
        log("GPU", gpu, slowest);
        log(vulkan ? "previous fence" : "glFinish", wait, slowest);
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
