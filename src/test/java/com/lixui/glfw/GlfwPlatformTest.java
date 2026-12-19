package com.lixui.glfw;

import com.lixui.platform.Cursor;
import com.lixui.platform.CustomCursor;
import com.lixui.render.ImageData;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GlfwPlatformTest {
    @Test
    void cursorOwnsItsPixelsAndValidatesTheHotspot() {
        ImageData image = new ImageData(2, 1, new byte[8]);
        CustomCursor cursor = new CustomCursor(image, 1, 0);
        image.pixels()[0] = 100;
        cursor.image().pixels()[0] = 50;
        assertEquals(0, cursor.image().pixels()[0]);
        assertThrows(IllegalArgumentException.class, () -> new CustomCursor(image, 2, 0));
        assertThrows(IllegalArgumentException.class, () -> new CustomCursor(image, 0, -1));
    }

    @Test
    void copiesTextLargerThanTheDefaultMemoryStack() {
        Assumptions.assumeTrue(GLFW.glfwInit(), "GLFW display unavailable.");
        long window = 0;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
            window = GLFW.glfwCreateWindow(64, 64, "LixUI clipboard test", 0, 0);
            Assumptions.assumeTrue(window != 0, "GLFW window unavailable.");
            try (GlfwPlatform platform = GlfwPlatform.install(window)) {
                String text = "x".repeat(256 * 1024);

                platform.setClipboardText(text);

                assertEquals(text, platform.clipboardText());
                assertThrows(IllegalArgumentException.class, () -> platform.setClipboardText("a\0b"));
                assertThrows(IllegalArgumentException.class, () -> platform.openUri("relative"));
                ImageData image = new ImageData(32, 32, new byte[4096]);
                CustomCursor cursor = new CustomCursor(image, 16, 16);
                platform.setCustomCursor(cursor);
                platform.setCursor(Cursor.POINTER);
                platform.setCustomCursor(cursor);
                platform.setCustomCursor(new CustomCursor(image, 0, 0));
                platform.setCursor(Cursor.DEFAULT);
                assertEquals(GLFW.GLFW_NO_ERROR, GLFW.glfwGetError(null));
            }
        } finally {
            if (window != 0) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
        }
    }
}
