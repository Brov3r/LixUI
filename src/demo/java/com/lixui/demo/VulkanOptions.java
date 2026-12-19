package com.lixui.demo;

import org.lwjgl.vulkan.KHRSurface;

import java.nio.IntBuffer;
import java.util.Locale;

/** Presentation preferences shared by the Vulkan demo and scripted workloads. */
record VulkanOptions(int slots, Present present, int samples) {
    static final VulkanOptions DEFAULT = new VulkanOptions(2, Present.FIFO, 4);

    enum Present {
        /** Ordered, refresh-synchronized presentation. */
        FIFO(KHRSurface.VK_PRESENT_MODE_FIFO_KHR),
        /** Replace an image waiting for the next refresh. */
        MAILBOX(KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR),
        /** Present immediately with possible tearing. */
        IMMEDIATE(KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR);

        private final int value;

        Present(int value) {
            this.value = value;
        }

        int value() {
            return value;
        }
    }

    VulkanOptions {
        if (slots < 1 || slots > 2) {
            throw new IllegalArgumentException("Expected --in-flight=1 or 2.");
        }
    }

    static VulkanOptions parse(String... args) {
        int count = DEFAULT.slots;
        Present mode = DEFAULT.present;
        int samples = DEFAULT.samples;
        for (String arg : args) {
            if (arg.startsWith("--present=")) {
                mode = Present.valueOf(arg.substring(10).toUpperCase(Locale.ROOT));
            } else if (arg.startsWith("--in-flight=")) {
                count = Integer.parseInt(arg.substring(12));
            } else if (arg.startsWith("--samples=")) {
                samples = Integer.parseInt(arg.substring(10));
            }
        }
        return new VulkanOptions(count, mode, samples);
    }

    Present supported(IntBuffer modes) {
        for (int i = modes.position(); i < modes.limit(); i++) {
            if (modes.get(i) == present.value) {
                return present;
            }
        }
        return Present.FIFO;
    }
}
