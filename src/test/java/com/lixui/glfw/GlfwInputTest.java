package com.lixui.glfw;

import com.lixui.input.event.CharTyped;
import com.lixui.input.event.FocusChanged;
import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.event.KeyPressed;
import com.lixui.input.event.KeyReleased;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.PointerEntered;
import com.lixui.input.event.PointerExited;
import com.lixui.input.event.PointerMoved;
import com.lixui.input.event.PointerPressed;
import com.lixui.input.event.PointerReleased;
import com.lixui.input.event.PointerScrolled;
import com.lixui.input.event.TextComposition;
import com.lixui.geometry.Rect;
import com.lixui.widget.Widget;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.container.ScrollPanel;
import com.lixui.widget.testsupport.TestBackend;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWCharCallback;
import org.lwjgl.glfw.GLFWCursorPosCallback;
import org.lwjgl.glfw.GLFWKeyCallback;
import org.lwjgl.glfw.GLFWMouseButtonCallback;
import org.lwjgl.glfw.GLFWPreeditCallback;
import org.lwjgl.glfw.GLFWScrollCallback;
import org.lwjgl.glfw.GLFWWindowFocusCallback;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GlfwInputTest {
    @Test
    void filtersNativeWheelOverUiAndForwardsBothAxesOutside() {
        Assumptions.assumeTrue(GLFW.glfwInit());
        long window = 0;
        double[] deltas = new double[2];
        try (GLFWScrollCallback host = GLFWScrollCallback.create((w, x, y) -> {
            deltas[0] += x;
            deltas[1] += y;
        }); WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
            window = GLFW.glfwCreateWindow(64, 64, "Wheel", 0, 0);
            Assumptions.assumeTrue(window != 0);
            GLFW.glfwSetScrollCallback(window, host);
            ScrollPanel panel = new ScrollPanel();
            panel.setBounds(new Rect(0, 0, 44, 44));
            Widget content = new Widget() { };
            content.setSize(200, 200);
            panel.setContent(content);
            ui.add(panel);
            ui.layout();
            try (GlfwInput adapter = GlfwInput.installFiltered(window, ui::processInput)) {
                ui.processInput(new FocusChanged(true));
                GLFWCursorPosCallback move = GLFW.glfwSetCursorPosCallback(window, null);
                GLFW.glfwSetCursorPosCallback(window, move);
                GLFWScrollCallback wheel = GLFW.glfwSetScrollCallback(window, null);
                GLFW.glfwSetScrollCallback(window, wheel);
                move.invoke(window, 10, 10);
                wheel.invoke(window, 0.25, -0.5);
                ui.update(1);
                assertEquals(12, panel.scrollX());
                assertEquals(24, panel.scrollY());
                move.invoke(window, 56, 56);
                wheel.invoke(window, -0.375, 0.125);
                assertEquals(-0.375, deltas[0]);
                assertEquals(0.125, deltas[1]);
                adapter.setRelativePointer(true);
                move.invoke(window, -10000, -10000);
                wheel.invoke(window, 0.5, -0.5);
                assertEquals(0.125, deltas[1]);
            }
            assertEquals(host.address(), GLFW.glfwSetScrollCallback(window, null).address());
        } finally {
            if (window != 0) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
        }
    }

    @Test
    void copiesPreeditCodepointsAndRestoresTheHostCallback() {
        Assumptions.assumeTrue(GLFW.glfwInit(), "GLFW display unavailable.");
        long window = 0;
        int[] calls = {0};
        try (GLFWPreeditCallback host = GLFWPreeditCallback.create((w, n, p, b, s, f, c) -> calls[0]++);
                MemoryStack stack = MemoryStack.stackPush()) {
            Assumptions.assumeTrue(GLFW.Functions.SetPreeditCallback != MemoryUtil.NULL);
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
            window = GLFW.glfwCreateWindow(64, 64, "LixUI IME", 0, 0);
            Assumptions.assumeTrue(window != 0, "GLFW window unavailable.");
            GLFW.glfwSetPreeditCallback(window, host);
            InputState input = new InputState();
            try (GlfwInput adapter = GlfwInput.install(window, input)) {
                GLFWPreeditCallback callback = GLFW.glfwSetPreeditCallback(window, null);
                GLFW.glfwSetPreeditCallback(window, callback);
                callback.invoke(window, 2, MemoryUtil.memAddress(stack.ints(0x1F600, '字')), 0, 0, 0, 1);
                callback.invoke(window, 0, 0, 0, 0, 0, 0);
                assertEquals(new TextComposition("", "😀字", 2), input.poll());
                assertEquals(new TextComposition("", "", 0), input.poll());
                assertEquals(2, calls[0]);
            }
            assertEquals(host.address(), GLFW.glfwSetPreeditCallback(window, null).address());
        } finally {
            if (window != 0) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
        }
    }

    @Test
    void synthesizesCrossingsDuringCaptureWhenNativeLeaveIsDelayed() {
        Assumptions.assumeTrue(GLFW.glfwInit(), "GLFW display unavailable.");
        long window = 0;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
            window = GLFW.glfwCreateWindow(64, 64, "LixUI capture", 0, 0);
            Assumptions.assumeTrue(window != 0, "GLFW window unavailable.");
            InputState input = new InputState();
            try (GlfwInput adapter = GlfwInput.install(window, input)) {
                GLFWCursorPosCallback move = GLFW.glfwSetCursorPosCallback(window, null);
                GLFWMouseButtonCallback mouse = GLFW.glfwSetMouseButtonCallback(window, null);
                move.invoke(window, 12, 12);
                mouse.invoke(window, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS, 0);
                input.clear();
                move.invoke(window, -10, 12);
                move.invoke(window, 5, 12);
                assertEquals(new PointerExited(-10, 12), input.poll());
                assertEquals(new PointerMoved(-10, 12), input.poll());
                assertEquals(new PointerEntered(5, 12), input.poll());
                assertEquals(new PointerMoved(5, 12), input.poll());
            }
        } finally {
            if (window != 0) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
        }
    }

    @Test
    void preservesLaterHostChangesAndProtectsNestedCallbackLifetimes() {
        Assumptions.assumeTrue(GLFW.glfwInit(), "GLFW display unavailable.");
        long window = 0;
        try (GLFWKeyCallback replacement = GLFWKeyCallback.create((w, key, scan, action, mods) -> { });
                GLFWCharCallback original = GLFWCharCallback.create((w, codepoint) -> { })) {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
            window = GLFW.glfwCreateWindow(64, 64, "LixUI callback ownership", 0, 0);
            Assumptions.assumeTrue(window != 0, "GLFW window unavailable.");
            GLFW.glfwSetCharCallback(window, original);
            InputState input = new InputState();
            try (GlfwInput first = GlfwInput.install(window, input)) {
                try (GlfwInput second = GlfwInput.install(window, new InputState())) {
                    assertThrows(IllegalStateException.class, first::close);
                }
                GLFWCharCallback restored = GLFW.glfwSetCharCallback(window, null);
                restored.invoke(window, 'z');
                assertEquals(new CharTyped('z'), input.poll());
                GLFW.glfwSetKeyCallback(window, replacement);
            }
            assertNull(GLFW.glfwSetCharCallback(window, null));
            assertEquals(replacement.address(), GLFW.glfwSetKeyCallback(window, null).address());
        } finally {
            if (window != 0) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
        }
    }

    @Test
    void translatesNativeCallbacksInOrderAndRestoresHostCallbacks() {
        Assumptions.assumeTrue(GLFW.glfwInit(), "GLFW display unavailable.");
        long window = 0;
        int[] hostCalls = {0};
        try (GLFWKeyCallback host = GLFWKeyCallback.create((handle, key, scan, action, mods) -> hostCalls[0]++)) {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
            window = GLFW.glfwCreateWindow(64, 64, "LixUI input test", 0, 0);
            Assumptions.assumeTrue(window != 0, "GLFW window unavailable.");
            GLFW.glfwSetKeyCallback(window, host);
            InputState input = new InputState();
            Modifiers modifiers = new Modifiers(true, true, false, false);
            try (GlfwInput adapter = GlfwInput.install(window, input)) {
                GLFWCursorPosCallback move = GLFW.glfwSetCursorPosCallback(window, null);
                GLFW.glfwSetCursorPosCallback(window, move);
                GLFWMouseButtonCallback mouse = GLFW.glfwSetMouseButtonCallback(window, null);
                GLFW.glfwSetMouseButtonCallback(window, mouse);
                GLFWScrollCallback scroll = GLFW.glfwSetScrollCallback(window, null);
                GLFW.glfwSetScrollCallback(window, scroll);
                GLFWKeyCallback key = GLFW.glfwSetKeyCallback(window, null);
                GLFW.glfwSetKeyCallback(window, key);
                GLFWCharCallback character = GLFW.glfwSetCharCallback(window, null);
                GLFW.glfwSetCharCallback(window, character);
                GLFWWindowFocusCallback focus = GLFW.glfwSetWindowFocusCallback(window, null);
                GLFW.glfwSetWindowFocusCallback(window, focus);

                int mods = GLFW.GLFW_MOD_SHIFT | GLFW.GLFW_MOD_CONTROL;
                move.invoke(window, 12.5, 24.25);
                mouse.invoke(window, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS, mods);
                scroll.invoke(window, -1, 2);
                mouse.invoke(window, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE, mods);
                key.invoke(window, GLFW.GLFW_KEY_A, 0, GLFW.GLFW_REPEAT, mods);
                key.invoke(window, GLFW.GLFW_KEY_A, 0, GLFW.GLFW_RELEASE, mods);
                character.invoke(window, 0x1F600);
                focus.invoke(window, false);

                assertEquals(new PointerMoved(12.5f, 24.25f), input.poll());
                assertEquals(new PointerPressed(12.5f, 24.25f, MouseButton.LEFT, modifiers), input.poll());
                assertEquals(new PointerScrolled(12.5f, 24.25f, -1, 2), input.poll());
                assertEquals(new PointerReleased(12.5f, 24.25f, MouseButton.LEFT, modifiers), input.poll());
                assertEquals(new KeyPressed(Key.A, modifiers, true), input.poll());
                assertEquals(new KeyReleased(Key.A, modifiers), input.poll());
                assertEquals(new CharTyped(0x1F600), input.poll());
                assertEquals(new FocusChanged(false), input.poll());
                assertNull(input.poll());
                assertEquals(2, hostCalls[0]);
            }
            GLFWKeyCallback restored = GLFW.glfwSetKeyCallback(window, null);
            assertEquals(host.address(), restored.address());
            assertNull(GLFW.glfwSetCursorPosCallback(window, null));
            assertNull(GLFW.glfwSetMouseButtonCallback(window, null));
            assertNull(GLFW.glfwSetScrollCallback(window, null));
            assertNull(GLFW.glfwSetCharCallback(window, null));
            assertNull(GLFW.glfwSetWindowFocusCallback(window, null));
        } finally {
            if (window != 0) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
        }
    }
}
