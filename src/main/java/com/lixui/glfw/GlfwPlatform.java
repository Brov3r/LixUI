package com.lixui.glfw;

import com.lixui.geometry.Rect;
import com.lixui.platform.Cursor;
import com.lixui.platform.CustomCursor;
import com.lixui.platform.UiPlatform;
import com.lixui.render.ImageData;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * A GLFW implementation of clipboard access, cursor changes and URI opening.
 * Standard cursors are created lazily and released by {@link #close()}.
 * The adapter must be closed before its window is destroyed, on the thread that owns the GLFW
 * event loop.
 */
public final class GlfwPlatform implements UiPlatform, AutoCloseable {
    private final long window;
    private final Map<Cursor, Long> cursors = new EnumMap<>(Cursor.class);
    private CustomCursor custom;
    private long customHandle;
    private boolean closed;
    private Rect inputArea;

    private GlfwPlatform(long window) {
        this.window = window;
    }

    /**
     * Creates an adapter for a GLFW window.
     *
     * @param window GLFW window handle
     * @return the adapter, which must be closed before the window is destroyed
     * @throws IllegalArgumentException if {@code window} is not a valid handle
     */
    public static GlfwPlatform install(long window) {
        if (window == MemoryUtil.NULL) {
            throw new IllegalArgumentException("Window handle must not be null.");
        }
        return new GlfwPlatform(window);
    }

    /**
     * Returns the current clipboard text.
     *
     * @return the clipboard text, or an empty string when the clipboard is empty
     * @throws IllegalStateException if this adapter is closed
     */
    @Override
    public String clipboardText() {
        ensureOpen();
        String text = GLFW.glfwGetClipboardString(window);
        return text == null ? "" : text;
    }

    /**
     * Replaces the clipboard text.
     *
     * @param text text to copy
     * @throws NullPointerException if {@code text} is null
     * @throws IllegalArgumentException if the text contains an embedded NUL
     * @throws IllegalStateException if this adapter is closed
     */
    @Override
    public void setClipboardText(String text) {
        ensureOpen();
        String value = Objects.requireNonNull(text, "text");
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("GLFW clipboard strings cannot contain NUL.");
        }
        // The high-level binding encodes the string on the thread-local memory stack, whose default
        // size is too small for large selections. Encode on the heap instead.
        ByteBuffer encoded = MemoryUtil.memUTF8(value);
        try {
            GLFW.nglfwSetClipboardString(window, MemoryUtil.memAddress(encoded));
        } finally {
            MemoryUtil.memFree(encoded);
        }
    }

    /**
     * Changes the pointer cursor for the window.
     *
     * @param cursor requested cursor
     * @throws NullPointerException if {@code cursor} is null
     * @throws IllegalStateException if this adapter is closed
     */
    @Override
    public void setCursor(Cursor cursor) {
        ensureOpen();
        Objects.requireNonNull(cursor, "cursor");
        GLFW.glfwSetCursor(window, cursor == Cursor.DEFAULT ? MemoryUtil.NULL : handle(cursor));
    }

    /**
     * Updates the native candidate window when GLFW supports preedit positioning.
     *
     * @param bounds caret rectangle in logical window coordinates
     * @throws IllegalStateException if the adapter is closed
     * @throws NullPointerException if the rectangle is null
     */
    @Override
    public void setTextInputArea(Rect bounds) {
        ensureOpen();
        Objects.requireNonNull(bounds, "bounds");
        if (GLFW.Functions.SetPreeditCursorRectangle != MemoryUtil.NULL && !bounds.equals(inputArea)) {
            GLFW.glfwSetPreeditCursorRectangle(window, Math.round(bounds.x()), Math.round(bounds.y()),
                    Math.max(1, Math.round(bounds.width())), Math.max(1, Math.round(bounds.height())));
            inputArea = bounds;
        }
    }

    /**
     * Installs a native image cursor and retains only the last custom handle for reuse.
     *
     * @param cursor image and hotspot in physical pixels
     * @throws NullPointerException if the cursor is null
     * @throws IllegalStateException if the adapter is closed or GLFW rejects the image
     */
    @Override
    public void setCustomCursor(CustomCursor cursor) {
        ensureOpen();
        Objects.requireNonNull(cursor, "cursor");
        if (custom != cursor) {
            ImageData image = cursor.image();
            ByteBuffer pixels = MemoryUtil.memAlloc(image.pixels().length);
            long created;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                pixels.put(image.pixels()).flip();
                GLFWImage nativeImage = GLFWImage.malloc(stack).set(image.width(), image.height(), pixels);
                created = GLFW.glfwCreateCursor(nativeImage, cursor.hotspotX(), cursor.hotspotY());
            } finally {
                MemoryUtil.memFree(pixels);
            }
            if (created == MemoryUtil.NULL) {
                throw new IllegalStateException("GLFW could not create the cursor.");
            }
            GLFW.glfwSetCursor(window, created);
            if (customHandle != MemoryUtil.NULL) {
                GLFW.glfwDestroyCursor(customHandle);
            }
            customHandle = created;
            custom = cursor;
            return;
        }
        GLFW.glfwSetCursor(window, customHandle);
    }

    /**
     * Restores the default cursor and releases all standard and custom cursor handles.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        GLFW.glfwSetCursor(window, MemoryUtil.NULL);
        if (customHandle != MemoryUtil.NULL) {
            GLFW.glfwDestroyCursor(customHandle);
        }
        customHandle = MemoryUtil.NULL;
        custom = null;
        for (long cursor : cursors.values()) {
            if (cursor != MemoryUtil.NULL) {
                GLFW.glfwDestroyCursor(cursor);
            }
        }
        cursors.clear();
    }

    private long handle(Cursor cursor) {
        Long existing = cursors.get(cursor);
        if (existing != null) {
            return existing;
        }
        long created = GLFW.glfwCreateStandardCursor(shape(cursor));
        if (created != MemoryUtil.NULL) {
            // Do not cache failures so a later request can retry after the platform recovers.
            cursors.put(cursor, created);
        }
        return created;
    }

    private static int shape(Cursor cursor) {
        return switch (cursor) {
            case DEFAULT -> GLFW.GLFW_ARROW_CURSOR;
            case POINTER -> GLFW.GLFW_POINTING_HAND_CURSOR;
            case TEXT -> GLFW.GLFW_IBEAM_CURSOR;
            case CROSSHAIR -> GLFW.GLFW_CROSSHAIR_CURSOR;
            case MOVE -> GLFW.GLFW_RESIZE_ALL_CURSOR;
            case RESIZE_HORIZONTAL -> GLFW.GLFW_RESIZE_EW_CURSOR;
            case RESIZE_VERTICAL -> GLFW.GLFW_RESIZE_NS_CURSOR;
            case RESIZE_DIAGONAL -> GLFW.GLFW_RESIZE_NWSE_CURSOR;
            case RESIZE_DIAGONAL_INVERSE -> GLFW.GLFW_RESIZE_NESW_CURSOR;
            case NOT_ALLOWED -> GLFW.GLFW_NOT_ALLOWED_CURSOR;
        };
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("GLFW platform adapter is closed.");
        }
    }
}
