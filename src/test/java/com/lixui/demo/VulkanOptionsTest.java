package com.lixui.demo;

import org.junit.jupiter.api.Test;

import java.nio.IntBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VulkanOptionsTest {
    @Test
    void selectsOnlySupportedModesAndKeepsTheFifoFallback() {
        VulkanOptions options = VulkanOptions.parse("--in-flight=1", "--present=mailbox");
        assertEquals(1, options.slots());
        IntBuffer modes = IntBuffer.wrap(new int[]{VulkanOptions.Present.MAILBOX.value(),
                VulkanOptions.Present.FIFO.value()});
        assertEquals(VulkanOptions.Present.MAILBOX, options.supported(modes));
        modes.position(1);
        assertEquals(VulkanOptions.Present.FIFO, options.supported(modes));
        assertThrows(IllegalArgumentException.class, () -> VulkanOptions.parse("--in-flight=3"));
        assertThrows(IllegalArgumentException.class, () -> VulkanOptions.parse("--present=fast"));
    }
}
