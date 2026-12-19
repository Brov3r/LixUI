package com.lixui.glfw;

import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.CharTyped;
import com.lixui.input.event.FocusChanged;
import com.lixui.input.event.InputEvent;
import com.lixui.input.event.KeyPressed;
import com.lixui.input.event.KeyReleased;
import com.lixui.input.event.PointerEntered;
import com.lixui.input.event.PointerExited;
import com.lixui.input.event.PointerMoved;
import com.lixui.input.event.PointerPressed;
import com.lixui.input.event.PointerReleased;
import com.lixui.input.event.PointerScrolled;
import com.lixui.input.event.TextComposition;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWCharCallback;
import org.lwjgl.glfw.GLFWCursorEnterCallback;
import org.lwjgl.glfw.GLFWCursorPosCallback;
import org.lwjgl.glfw.GLFWKeyCallback;
import org.lwjgl.glfw.GLFWMouseButtonCallback;
import org.lwjgl.glfw.GLFWPreeditCallback;
import org.lwjgl.glfw.GLFWScrollCallback;
import org.lwjgl.glfw.GLFWWindowFocusCallback;
import org.lwjgl.system.Callback;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.DoubleBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * A GLFW input adapter that translates callbacks into backend-neutral {@link InputState} events.
 * Existing callbacks installed by the host are chained and restored on {@link #close()} unless
 * the host has since replaced them. Close adapters on one window in reverse installation order.
 * The host must stop chaining through an adapter's callbacks before closing it.
 * Pointer coordinates are reported in logical UI units, matching the window content size.
 * The adapter must be closed before its window is destroyed, on the thread that owns the GLFW
 * event loop.
 */
public final class GlfwInput implements AutoCloseable {
    // GLFW callback installation and removal are confined to the event thread.
    private static final Map<Long, GlfwInput> ACTIVE = new HashMap<>();
    private final long window;
    private final Predicate<InputEvent> input;
    private GlfwInput previousAdapter;
    private GLFWCursorPosCallback cursorPosCallback;
    private GLFWMouseButtonCallback mouseButtonCallback;
    private GLFWScrollCallback scrollCallback;
    private GLFWKeyCallback keyCallback;
    private GLFWCharCallback charCallback;
    private GLFWWindowFocusCallback focusCallback;
    private GLFWCursorEnterCallback cursorEnterCallback;
    private GLFWPreeditCallback preeditCallback;
    private GLFWPreeditCallback previousPreedit;
    private GLFWCursorPosCallback previousCursorPos;
    private GLFWMouseButtonCallback previousMouseButton;
    private GLFWScrollCallback previousScroll;
    private GLFWKeyCallback previousKey;
    private GLFWCharCallback previousChar;
    private GLFWWindowFocusCallback previousFocus;
    private GLFWCursorEnterCallback previousCursorEnter;
    private float pointerX;
    private float pointerY;
    private int pressedButtons;
    private boolean outsideDuringCapture;
    private int installedCallbacks;
    private boolean closed;

    private double lastX;
    private double lastY;
    private boolean relative;

    private GlfwInput(long window, Predicate<InputEvent> input) {
        this.window = window;
        this.input = input;
        readPointer();
    }

    /**
     * Installs the adapter on a window and starts forwarding events to the supplied input state.
     *
     * @param window GLFW window handle
     * @param input input state that receives the translated events
     * @return the installed adapter, which must be closed to restore the previous callbacks
     * @throws NullPointerException if {@code input} is null
     * @throws IllegalArgumentException if {@code window} is not a valid handle
     * @throws IllegalStateException if callback installation fails
     */
    public static GlfwInput install(long window, InputState input) {
        Objects.requireNonNull(input, "input");
        return installAdapter(window, event -> {
            input.add(event);
            return false;
        });
    }

    /**
     * Installs a synchronous filter such as {@code manager::processInput}. Consumed input skips
     * the previous host callback. Focus and cursor boundary notifications are always shared.
     * The filter receives the initial window focus state and must run on the GLFW event thread.
     *
     * @param window GLFW window handle
     * @param filter event handler returning true to suppress the host callback
     * @return adapter to close before destroying the window
     * @throws IllegalArgumentException if the handle is null
     * @throws NullPointerException if the filter is null
     */
    public static GlfwInput installFiltered(long window, Predicate<InputEvent> filter) {
        GlfwInput adapter = installAdapter(window, Objects.requireNonNull(filter, "filter"));
        try {
            filter.test(new FocusChanged(GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) != 0));
            return adapter;
        } catch (RuntimeException | Error failure) {
            adapter.close();
            throw failure;
        }
    }

    /**
     * Uses GLFW motion deltas to drive a bounded virtual pointer for games with a locked cursor.
     * The host retains control of cursor visibility and receives the original native coordinates.
     *
     * @param enabled true to start a virtual pointer at the center of the window
     * @throws IllegalStateException if the adapter is closed
     */
    public void setRelativePointer(boolean enabled) {
        if (closed) {
            throw new IllegalStateException("GLFW input adapter is closed.");
        }
        if (relative != enabled) {
            relative = enabled;
            readPointer();
            if (enabled) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer size = stack.mallocInt(2);
                    GLFW.glfwGetWindowSize(window, size, size.slice(1, 1));
                    pointerX = size.get(0) / 2f;
                    pointerY = size.get(1) / 2f;
                }
            }
            outsideDuringCapture = false;
            input.test(new PointerEntered(pointerX, pointerY));
        }
    }

    private static GlfwInput installAdapter(long window, Predicate<InputEvent> input) {
        if (window == MemoryUtil.NULL) {
            throw new IllegalArgumentException("Window handle must not be null.");
        }
        GlfwInput adapter = new GlfwInput(window, input);
        adapter.previousAdapter = ACTIVE.put(window, adapter);
        try {
            adapter.attach();
            return adapter;
        } catch (RuntimeException | Error exception) {
            adapter.close();
            throw exception;
        }
    }

    /**
     * Restores callbacks still owned by this adapter and releases their native resources.
     * A later host replacement or removal is preserved.
     *
     * @throws IllegalStateException if another adapter on this window must be closed first
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        if (ACTIVE.get(window) != this) {
            throw new IllegalStateException("Close GLFW input adapters in reverse installation order.");
        }
        if (previousAdapter == null) {
            ACTIVE.remove(window);
        } else {
            ACTIVE.put(window, previousAdapter);
            previousAdapter = null;
        }
        closed = true;
        // Restore only the callbacks that replaced a host callback; a failed installation must not
        // clear host callbacks that were never touched.
        if (installedCallbacks > 0) {
            restore(cursorPosCallback, previousCursorPos, value -> GLFW.glfwSetCursorPosCallback(window, value));
        }
        if (installedCallbacks > 1) {
            restore(mouseButtonCallback, previousMouseButton,
                    value -> GLFW.glfwSetMouseButtonCallback(window, value));
        }
        if (installedCallbacks > 2) {
            restore(scrollCallback, previousScroll, value -> GLFW.glfwSetScrollCallback(window, value));
        }
        if (installedCallbacks > 3) {
            restore(keyCallback, previousKey, value -> GLFW.glfwSetKeyCallback(window, value));
        }
        if (installedCallbacks > 4) {
            restore(charCallback, previousChar, value -> GLFW.glfwSetCharCallback(window, value));
        }
        if (installedCallbacks > 5) {
            restore(focusCallback, previousFocus, value -> GLFW.glfwSetWindowFocusCallback(window, value));
        }
        if (installedCallbacks > 6) {
            restore(cursorEnterCallback, previousCursorEnter,
                    value -> GLFW.glfwSetCursorEnterCallback(window, value));
        }
        if (installedCallbacks > 7) {
            restore(preeditCallback, previousPreedit, value -> GLFW.glfwSetPreeditCallback(window, value));
        }
        installedCallbacks = 0;
        free(preeditCallback);
        preeditCallback = null;
        free(cursorPosCallback);
        free(mouseButtonCallback);
        free(scrollCallback);
        free(keyCallback);
        free(charCallback);
        free(focusCallback);
        free(cursorEnterCallback);
        cursorPosCallback = null;
        mouseButtonCallback = null;
        scrollCallback = null;
        keyCallback = null;
        charCallback = null;
        focusCallback = null;
        cursorEnterCallback = null;
    }

    private static <T extends Callback> void restore(T own, T previous, UnaryOperator<T> swap) {
        // GLFW exposes the current callback only through the setter's return value.
        T current = swap.apply(previous);
        if (current == null || current.address() != own.address()) {
            swap.apply(current);
        }
    }

    private void attach() {
        cursorPosCallback = GLFWCursorPosCallback.create(this::onCursorPos);
        mouseButtonCallback = GLFWMouseButtonCallback.create(this::onMouseButton);
        scrollCallback = GLFWScrollCallback.create(this::onScroll);
        keyCallback = GLFWKeyCallback.create(this::onKey);
        charCallback = GLFWCharCallback.create(this::onChar);
        focusCallback = GLFWWindowFocusCallback.create(this::onFocus);
        cursorEnterCallback = GLFWCursorEnterCallback.create(this::onCursorEnter);

        previousCursorPos = GLFW.glfwSetCursorPosCallback(window, cursorPosCallback);
        installedCallbacks = 1;
        previousMouseButton = GLFW.glfwSetMouseButtonCallback(window, mouseButtonCallback);
        installedCallbacks = 2;
        previousScroll = GLFW.glfwSetScrollCallback(window, scrollCallback);
        installedCallbacks = 3;
        previousKey = GLFW.glfwSetKeyCallback(window, keyCallback);
        installedCallbacks = 4;
        previousChar = GLFW.glfwSetCharCallback(window, charCallback);
        installedCallbacks = 5;
        previousFocus = GLFW.glfwSetWindowFocusCallback(window, focusCallback);
        installedCallbacks = 6;
        previousCursorEnter = GLFW.glfwSetCursorEnterCallback(window, cursorEnterCallback);
        installedCallbacks = 7;
        if (GLFW.Functions.SetPreeditCallback != MemoryUtil.NULL) {
            preeditCallback = GLFWPreeditCallback.create(this::onPreedit);
            previousPreedit = GLFW.glfwSetPreeditCallback(window, preeditCallback);
            installedCallbacks = 8;
        }
    }

    private void onPreedit(long handle, int count, long characters, int blocks, long sizes,
                           int focusedBlock, int caret) {
        StringBuilder preview = new StringBuilder();
        int offset = 0;
        if (count > 0 && characters != MemoryUtil.NULL) {
            IntBuffer codes = MemoryUtil.memIntBuffer(characters, count);
            for (int i = 0; i < count; i++) {
                int code = codes.get(i);
                if (Character.isValidCodePoint(code) && (code < Character.MIN_SURROGATE
                        || code > Character.MAX_SURROGATE)) {
                    preview.appendCodePoint(code);
                }
                if (i < caret) {
                    offset = preview.length();
                }
            }
        }
        boolean consumed = input.test(new TextComposition("", preview.toString(), offset));
        if (!consumed && previousPreedit != null) {
            previousPreedit.invoke(handle, count, characters, blocks, sizes, focusedBlock, caret);
        }
    }

    private void onCursorPos(long ignoredWindow, double xpos, double ypos) {
        pointerX = (float) (relative ? pointerX + xpos - lastX : xpos);
        pointerY = (float) (relative ? pointerY + ypos - lastY : ypos);
        lastX = xpos;
        lastY = ypos;
        // Native mouse capture can delay the leave callback until the last button is released.
        if (relative || pressedButtons != 0 || outsideDuringCapture) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer width = stack.mallocInt(1);
                IntBuffer height = stack.mallocInt(1);
                GLFW.glfwGetWindowSize(window, width, height);
                if (relative) {
                    pointerX = Math.clamp(pointerX, 0, Math.max(0, width.get(0) - 1));
                    pointerY = Math.clamp(pointerY, 0, Math.max(0, height.get(0) - 1));
                }
                boolean outside = !relative && (xpos < 0 || ypos < 0 || xpos >= width.get(0) || ypos >= height.get(0));
                if (outside != outsideDuringCapture) {
                    outsideDuringCapture = outside;
                    if (outside) {
                        input.test(new PointerExited(pointerX, pointerY));
                    } else {
                        input.test(new PointerEntered(pointerX, pointerY));
                    }
                }
            }
        }
        boolean consumed = input.test(new PointerMoved(pointerX, pointerY));
        if (!consumed && previousCursorPos != null) {
            previousCursorPos.invoke(ignoredWindow, xpos, ypos);
        }
    }

    private void onMouseButton(long ignoredWindow, int button, int action, int mods) {
        MouseButton mouseButton = mouseButton(button);
        boolean consumed = false;
        if (mouseButton != null) {
            Modifiers modifiers = modifiers(mods);
            if (action == GLFW.GLFW_PRESS) {
                pressedButtons |= 1 << button;
                consumed = input.test(new PointerPressed(pointerX, pointerY, mouseButton, modifiers));
            } else if (action == GLFW.GLFW_RELEASE) {
                pressedButtons &= ~(1 << button);
                consumed = input.test(new PointerReleased(pointerX, pointerY, mouseButton, modifiers));
            }
        }
        if (!consumed && previousMouseButton != null) {
            previousMouseButton.invoke(ignoredWindow, button, action, mods);
        }
    }

    private void onScroll(long ignoredWindow, double xoffset, double yoffset) {
        boolean consumed = input.test(new PointerScrolled(pointerX, pointerY, (float) xoffset, (float) yoffset));
        if (!consumed && previousScroll != null) {
            previousScroll.invoke(ignoredWindow, xoffset, yoffset);
        }
    }

    private void onKey(long ignoredWindow, int key, int scancode, int action, int mods) {
        Key mappedKey = key(key);
        Modifiers modifiers = modifiers(mods);
        boolean consumed = false;
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) {
            consumed = input.test(new KeyPressed(mappedKey, modifiers, action == GLFW.GLFW_REPEAT));
        } else if (action == GLFW.GLFW_RELEASE) {
            consumed = input.test(new KeyReleased(mappedKey, modifiers));
        }
        if (!consumed && previousKey != null) {
            previousKey.invoke(ignoredWindow, key, scancode, action, mods);
        }
    }

    private void onChar(long ignoredWindow, int codepoint) {
        boolean consumed = input.test(new CharTyped(codepoint));
        if (!consumed && previousChar != null) {
            previousChar.invoke(ignoredWindow, codepoint);
        }
    }

    private void onFocus(long ignoredWindow, boolean focused) {
        if (!focused) {
            pressedButtons = 0;
        }
        input.test(new FocusChanged(focused));
        if (previousFocus != null) {
            previousFocus.invoke(ignoredWindow, focused);
        }
    }

    private void onCursorEnter(long ignoredWindow, boolean entered) {
        if (!relative) {
            readPointer();
            if (entered) {
                outsideDuringCapture = false;
                input.test(new PointerEntered(pointerX, pointerY));
            } else {
                input.test(new PointerExited(pointerX, pointerY));
            }
        }
        if (previousCursorEnter != null) {
            previousCursorEnter.invoke(ignoredWindow, entered);
        }
    }

    private void readPointer() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            DoubleBuffer xpos = stack.mallocDouble(1);
            DoubleBuffer ypos = stack.mallocDouble(1);
            GLFW.glfwGetCursorPos(window, xpos, ypos);
            lastX = xpos.get(0);
            lastY = ypos.get(0);
            pointerX = (float) lastX;
            pointerY = (float) lastY;
        }
    }

    private static void free(Callback callback) {
        if (callback != null) {
            callback.free();
        }
    }

    private static Modifiers modifiers(int mods) {
        return new Modifiers(
                (mods & GLFW.GLFW_MOD_SHIFT) != 0,
                (mods & GLFW.GLFW_MOD_CONTROL) != 0,
                (mods & GLFW.GLFW_MOD_ALT) != 0,
                (mods & GLFW.GLFW_MOD_SUPER) != 0);
    }

    private static MouseButton mouseButton(int button) {
        return switch (button) {
            case GLFW.GLFW_MOUSE_BUTTON_LEFT -> MouseButton.LEFT;
            case GLFW.GLFW_MOUSE_BUTTON_RIGHT -> MouseButton.RIGHT;
            case GLFW.GLFW_MOUSE_BUTTON_MIDDLE -> MouseButton.MIDDLE;
            case GLFW.GLFW_MOUSE_BUTTON_4 -> MouseButton.BUTTON_4;
            case GLFW.GLFW_MOUSE_BUTTON_5 -> MouseButton.BUTTON_5;
            case GLFW.GLFW_MOUSE_BUTTON_6 -> MouseButton.BUTTON_6;
            case GLFW.GLFW_MOUSE_BUTTON_7 -> MouseButton.BUTTON_7;
            case GLFW.GLFW_MOUSE_BUTTON_8 -> MouseButton.BUTTON_8;
            default -> null;
        };
    }

    private static Key key(int key) {
        return switch (key) {
            case GLFW.GLFW_KEY_A -> Key.A;
            case GLFW.GLFW_KEY_B -> Key.B;
            case GLFW.GLFW_KEY_C -> Key.C;
            case GLFW.GLFW_KEY_D -> Key.D;
            case GLFW.GLFW_KEY_E -> Key.E;
            case GLFW.GLFW_KEY_F -> Key.F;
            case GLFW.GLFW_KEY_G -> Key.G;
            case GLFW.GLFW_KEY_H -> Key.H;
            case GLFW.GLFW_KEY_I -> Key.I;
            case GLFW.GLFW_KEY_J -> Key.J;
            case GLFW.GLFW_KEY_K -> Key.K;
            case GLFW.GLFW_KEY_L -> Key.L;
            case GLFW.GLFW_KEY_M -> Key.M;
            case GLFW.GLFW_KEY_N -> Key.N;
            case GLFW.GLFW_KEY_O -> Key.O;
            case GLFW.GLFW_KEY_P -> Key.P;
            case GLFW.GLFW_KEY_Q -> Key.Q;
            case GLFW.GLFW_KEY_R -> Key.R;
            case GLFW.GLFW_KEY_S -> Key.S;
            case GLFW.GLFW_KEY_T -> Key.T;
            case GLFW.GLFW_KEY_U -> Key.U;
            case GLFW.GLFW_KEY_V -> Key.V;
            case GLFW.GLFW_KEY_W -> Key.W;
            case GLFW.GLFW_KEY_X -> Key.X;
            case GLFW.GLFW_KEY_Y -> Key.Y;
            case GLFW.GLFW_KEY_Z -> Key.Z;
            case GLFW.GLFW_KEY_0 -> Key.DIGIT_0;
            case GLFW.GLFW_KEY_1 -> Key.DIGIT_1;
            case GLFW.GLFW_KEY_2 -> Key.DIGIT_2;
            case GLFW.GLFW_KEY_3 -> Key.DIGIT_3;
            case GLFW.GLFW_KEY_4 -> Key.DIGIT_4;
            case GLFW.GLFW_KEY_5 -> Key.DIGIT_5;
            case GLFW.GLFW_KEY_6 -> Key.DIGIT_6;
            case GLFW.GLFW_KEY_7 -> Key.DIGIT_7;
            case GLFW.GLFW_KEY_8 -> Key.DIGIT_8;
            case GLFW.GLFW_KEY_9 -> Key.DIGIT_9;
            case GLFW.GLFW_KEY_ESCAPE -> Key.ESCAPE;
            case GLFW.GLFW_KEY_ENTER -> Key.ENTER;
            case GLFW.GLFW_KEY_TAB -> Key.TAB;
            case GLFW.GLFW_KEY_SPACE -> Key.SPACE;
            case GLFW.GLFW_KEY_BACKSPACE -> Key.BACKSPACE;
            case GLFW.GLFW_KEY_DELETE -> Key.DELETE;
            case GLFW.GLFW_KEY_INSERT -> Key.INSERT;
            case GLFW.GLFW_KEY_LEFT -> Key.LEFT;
            case GLFW.GLFW_KEY_RIGHT -> Key.RIGHT;
            case GLFW.GLFW_KEY_UP -> Key.UP;
            case GLFW.GLFW_KEY_DOWN -> Key.DOWN;
            case GLFW.GLFW_KEY_HOME -> Key.HOME;
            case GLFW.GLFW_KEY_END -> Key.END;
            case GLFW.GLFW_KEY_PAGE_UP -> Key.PAGE_UP;
            case GLFW.GLFW_KEY_PAGE_DOWN -> Key.PAGE_DOWN;
            case GLFW.GLFW_KEY_LEFT_SHIFT -> Key.SHIFT_LEFT;
            case GLFW.GLFW_KEY_RIGHT_SHIFT -> Key.SHIFT_RIGHT;
            case GLFW.GLFW_KEY_LEFT_CONTROL -> Key.CONTROL_LEFT;
            case GLFW.GLFW_KEY_RIGHT_CONTROL -> Key.CONTROL_RIGHT;
            case GLFW.GLFW_KEY_LEFT_ALT -> Key.ALT_LEFT;
            case GLFW.GLFW_KEY_RIGHT_ALT -> Key.ALT_RIGHT;
            case GLFW.GLFW_KEY_LEFT_SUPER -> Key.SUPER_LEFT;
            case GLFW.GLFW_KEY_RIGHT_SUPER -> Key.SUPER_RIGHT;
            case GLFW.GLFW_KEY_CAPS_LOCK -> Key.CAPS_LOCK;
            case GLFW.GLFW_KEY_F1 -> Key.F1;
            case GLFW.GLFW_KEY_F2 -> Key.F2;
            case GLFW.GLFW_KEY_F3 -> Key.F3;
            case GLFW.GLFW_KEY_F4 -> Key.F4;
            case GLFW.GLFW_KEY_F5 -> Key.F5;
            case GLFW.GLFW_KEY_F6 -> Key.F6;
            case GLFW.GLFW_KEY_F7 -> Key.F7;
            case GLFW.GLFW_KEY_F8 -> Key.F8;
            case GLFW.GLFW_KEY_F9 -> Key.F9;
            case GLFW.GLFW_KEY_F10 -> Key.F10;
            case GLFW.GLFW_KEY_F11 -> Key.F11;
            case GLFW.GLFW_KEY_F12 -> Key.F12;
            case GLFW.GLFW_KEY_MINUS -> Key.MINUS;
            case GLFW.GLFW_KEY_EQUAL -> Key.EQUAL;
            case GLFW.GLFW_KEY_LEFT_BRACKET -> Key.LEFT_BRACKET;
            case GLFW.GLFW_KEY_RIGHT_BRACKET -> Key.RIGHT_BRACKET;
            case GLFW.GLFW_KEY_BACKSLASH -> Key.BACKSLASH;
            case GLFW.GLFW_KEY_SEMICOLON -> Key.SEMICOLON;
            case GLFW.GLFW_KEY_APOSTROPHE -> Key.APOSTROPHE;
            case GLFW.GLFW_KEY_GRAVE_ACCENT -> Key.GRAVE;
            case GLFW.GLFW_KEY_COMMA -> Key.COMMA;
            case GLFW.GLFW_KEY_PERIOD -> Key.PERIOD;
            case GLFW.GLFW_KEY_SLASH -> Key.SLASH;
            case GLFW.GLFW_KEY_SCROLL_LOCK -> Key.SCROLL_LOCK;
            case GLFW.GLFW_KEY_NUM_LOCK -> Key.NUM_LOCK;
            case GLFW.GLFW_KEY_PRINT_SCREEN -> Key.PRINT_SCREEN;
            case GLFW.GLFW_KEY_PAUSE -> Key.PAUSE;
            case GLFW.GLFW_KEY_MENU -> Key.MENU;
            case GLFW.GLFW_KEY_F13 -> Key.F13;
            case GLFW.GLFW_KEY_F14 -> Key.F14;
            case GLFW.GLFW_KEY_F15 -> Key.F15;
            case GLFW.GLFW_KEY_F16 -> Key.F16;
            case GLFW.GLFW_KEY_F17 -> Key.F17;
            case GLFW.GLFW_KEY_F18 -> Key.F18;
            case GLFW.GLFW_KEY_F19 -> Key.F19;
            case GLFW.GLFW_KEY_F20 -> Key.F20;
            case GLFW.GLFW_KEY_F21 -> Key.F21;
            case GLFW.GLFW_KEY_F22 -> Key.F22;
            case GLFW.GLFW_KEY_F23 -> Key.F23;
            case GLFW.GLFW_KEY_F24 -> Key.F24;
            case GLFW.GLFW_KEY_F25 -> Key.F25;
            case GLFW.GLFW_KEY_KP_0 -> Key.KEYPAD_0;
            case GLFW.GLFW_KEY_KP_1 -> Key.KEYPAD_1;
            case GLFW.GLFW_KEY_KP_2 -> Key.KEYPAD_2;
            case GLFW.GLFW_KEY_KP_3 -> Key.KEYPAD_3;
            case GLFW.GLFW_KEY_KP_4 -> Key.KEYPAD_4;
            case GLFW.GLFW_KEY_KP_5 -> Key.KEYPAD_5;
            case GLFW.GLFW_KEY_KP_6 -> Key.KEYPAD_6;
            case GLFW.GLFW_KEY_KP_7 -> Key.KEYPAD_7;
            case GLFW.GLFW_KEY_KP_8 -> Key.KEYPAD_8;
            case GLFW.GLFW_KEY_KP_9 -> Key.KEYPAD_9;
            case GLFW.GLFW_KEY_KP_DECIMAL -> Key.KEYPAD_DECIMAL;
            case GLFW.GLFW_KEY_KP_DIVIDE -> Key.KEYPAD_DIVIDE;
            case GLFW.GLFW_KEY_KP_MULTIPLY -> Key.KEYPAD_MULTIPLY;
            case GLFW.GLFW_KEY_KP_SUBTRACT -> Key.KEYPAD_SUBTRACT;
            case GLFW.GLFW_KEY_KP_ADD -> Key.KEYPAD_ADD;
            case GLFW.GLFW_KEY_KP_ENTER -> Key.KEYPAD_ENTER;
            case GLFW.GLFW_KEY_KP_EQUAL -> Key.KEYPAD_EQUAL;
            case GLFW.GLFW_KEY_WORLD_1 -> Key.WORLD_1;
            case GLFW.GLFW_KEY_WORLD_2 -> Key.WORLD_2;
            default -> Key.UNKNOWN;
        };
    }
}
