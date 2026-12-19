package com.lixui.widget;

import com.lixui.geometry.Rect;
import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.CharTyped;
import com.lixui.input.event.FocusChanged;
import com.lixui.input.event.KeyPressed;
import com.lixui.input.event.KeyReleased;
import com.lixui.input.event.PointerEntered;
import com.lixui.input.event.PointerExited;
import com.lixui.input.event.PointerMoved;
import com.lixui.input.event.PointerPressed;
import com.lixui.input.event.PointerReleased;
import com.lixui.input.event.PointerScrolled;
import com.lixui.widget.container.ScrollPanel;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.CheckBox;
import com.lixui.widget.control.Input;
import com.lixui.widget.control.Keybind;
import com.lixui.widget.overlay.ModalDialog;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostInputTest {
    @Test
    void wheelDoesNotReachThePanelBehindANewModalOrAnInactiveWindow() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            ScrollPanel panel = new ScrollPanel();
            panel.setSize(200, 200);
            Widget rows = new Widget() { };
            rows.setSize(400, 400);
            panel.setContent(rows);
            ui.add(panel);
            ui.layout();
            PointerScrolled wheel = new PointerScrolled(10, 10, 0.125f, -0.25f);
            ModalDialog dialog = new ModalDialog();
            dialog.show(ui.context());
            assertTrue(ui.processInput(wheel));
            ui.layout();
            assertTrue(ui.processInput(wheel));
            dialog.close();
            ui.processInput(new FocusChanged(false));
            assertFalse(ui.processInput(wheel));
            ui.processInput(new FocusChanged(true));
            ui.processInput(new PointerExited(10, 10));
            assertFalse(ui.processInput(wheel));
            ui.update(1);
            assertEquals(0, panel.scrollX());
            assertEquals(0, panel.scrollY());
            ui.processInput(new PointerEntered(10, 10));
            assertTrue(ui.processInput(wheel));
            ui.update(1);
            assertEquals(6, panel.scrollX());
            assertEquals(12, panel.scrollY());
        }
    }

    @Test
    void routesFractionalWheelToNestedPanelsAndStopsAtTheUiBoundary() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            ScrollPanel outer = new ScrollPanel();
            outer.setSize(150, 100);
            ScrollPanel inner = new ScrollPanel();
            inner.setSize(150, 200);
            Widget rows = new Widget() { };
            rows.setSize(300, 400);
            inner.setContent(rows);
            outer.setContent(inner);
            ui.add(outer);
            ui.layout();
            PointerScrolled down = new PointerScrolled(20, 20, 0, -0.5f);
            assertTrue(ui.processInput(new PointerScrolled(20, 20, 0.25f, -0.125f)));
            assertTrue(ui.processInput(down));
            ui.update(1);
            assertEquals(12, inner.scrollX());
            assertEquals(30, inner.scrollY());
            assertEquals(0, outer.scrollY());
            inner.setScroll(0, 200);
            assertTrue(ui.processInput(down));
            ui.update(1);
            assertEquals(24, outer.scrollY());
            outer.setScroll(0, 100);
            assertTrue(ui.processInput(down));
            ui.update(1);
            assertEquals(100, outer.scrollY());
            PointerScrolled world = new PointerScrolled(180, 20, 0, -1);
            assertFalse(ui.processInput(world));
            assertTrue(ui.processInput(new PointerPressed(20, 20, MouseButton.LEFT, Modifiers.NONE)));
            assertTrue(ui.processInput(world));
            assertTrue(ui.processInput(new PointerReleased(180, 20, MouseButton.LEFT, Modifiers.NONE)));
            assertFalse(ui.processInput(world));
        }
    }

    @Test
    void retainsOwnersAcrossFocusChangesRemovalAndModalTransitions() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            Input field = new Input();
            field.setBounds(new Rect(0, 0, 100, 40));
            ui.add(field);
            ui.layout();
            assertFalse(ui.processInput(new KeyPressed(Key.W, Modifiers.NONE, false)));
            assertFalse(ui.processInput(new PointerPressed(150, 20, MouseButton.LEFT, Modifiers.NONE)));
            assertFalse(ui.processInput(new PointerMoved(20, 20)));
            assertFalse(ui.processInput(new PointerReleased(20, 20, MouseButton.LEFT, Modifiers.NONE)));
            assertTrue(ui.wantsMouse());
            assertTrue(ui.processInput(new PointerPressed(20, 20, MouseButton.LEFT, Modifiers.NONE)));
            assertTrue(ui.wantsKeyboard());
            assertTrue(ui.wantsTextInput());
            assertFalse(ui.processInput(new KeyReleased(Key.W, Modifiers.NONE)));
            assertTrue(ui.processInput(new KeyPressed(Key.X, Modifiers.NONE, false)));
            assertTrue(ui.processInput(new CharTyped('x')));
            assertEquals("x", field.text());
            ui.remove(field);
            assertTrue(ui.processInput(new PointerReleased(150, 20, MouseButton.LEFT, Modifiers.NONE)));
            assertTrue(ui.processInput(new KeyReleased(Key.X, Modifiers.NONE)));
            assertFalse(ui.wantsTextInput());
            ModalDialog dialog = new ModalDialog();
            dialog.show(ui.context());
            assertTrue(ui.wantsKeyboard());
            assertTrue(ui.processInput(new PointerScrolled(999, 999, 0, 1)));
            assertTrue(ui.processInput(new KeyPressed(Key.ESCAPE, Modifiers.NONE, false)));
            assertFalse(dialog.isOpen());
            assertTrue(ui.processInput(new KeyReleased(Key.ESCAPE, Modifiers.NONE)));
            assertFalse(ui.processInput(new FocusChanged(false)));
            assertFalse(ui.wantsMouse());
        }
    }

    @Test
    void windowBlurCancelsPendingKeysWhilePreservingLogicalFocus() {
        InputState queue = new InputState();
        try (WidgetManager ui = new WidgetManager(queue, new TestBackend())) {
            Button button = new Button();
            CheckBox box = new CheckBox();
            int[] actions = {0};
            button.setOnAction(() -> actions[0]++);
            for (Widget widget : new Widget[]{button, box}) {
                ui.add(widget);
                ui.focus(widget);
                queue.keyPressed(Key.SPACE, Modifiers.NONE, false);
                queue.focusChanged(false);
                queue.focusChanged(true);
                queue.keyReleased(Key.SPACE, Modifiers.NONE);
                ui.update(0);
                assertSame(widget, ui.focused());
            }
            assertFalse(box.isChecked());
            assertEquals(0, actions[0]);
            ui.focus(button);
            queue.keyPressed(Key.KEYPAD_ENTER, Modifiers.NONE, false);
            queue.keyPressed(Key.KEYPAD_ENTER, Modifiers.NONE, true);
            ui.update(0);
            assertEquals(1, actions[0]);
        }
    }

    @Test
    void invalidPointerSamplesDoNotMoveOrActivateACapturedControl() {
        InputState queue = new InputState();
        try (WidgetManager ui = new WidgetManager(queue, new TestBackend())) {
            Keybind field = new Keybind();
            field.setBounds(new Rect(0, 0, 180, 36));
            ui.add(field);
            queue.pointerPressed(10, 10, MouseButton.LEFT, Modifiers.NONE);
            queue.pointerMoved(Float.NaN, 10);
            queue.pointerReleased(10, Float.POSITIVE_INFINITY, MouseButton.LEFT, Modifiers.NONE);
            ui.update(0);
            assertFalse(field.isPressed());
            assertFalse(field.isCapturing());
            assertFalse(ui.blocksPointer(200, 10));
            queue.pointerPressed(10, 10, MouseButton.LEFT, Modifiers.NONE);
            queue.pointerReleased(10, 10, MouseButton.LEFT, Modifiers.NONE);
            queue.keyPressed(Key.UNKNOWN, Modifiers.NONE, false);
            ui.update(0);
            assertTrue(field.isCapturing());
            queue.focusChanged(false);
            ui.update(0);
            assertFalse(field.isCapturing());
        }
    }

    @Test
    void hostChecksBeforeDispatchAndKeepsOwnershipOfItsOwnPress() {
        InputState queue = new InputState();
        try (WidgetManager ui = new WidgetManager(queue, new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            Button button = new Button();
            button.setBounds(new Rect(10, 10, 80, 40));
            int[] actions = {0};
            button.setOnAction(() -> actions[0]++);
            ui.add(button);
            ui.layout();
            assertTrue(ui.blocksPointer(20, 20));
            ui.handle(new PointerPressed(20, 20, MouseButton.LEFT, Modifiers.NONE));
            assertTrue(ui.blocksPointer(150, 20));
            ui.handle(new PointerReleased(150, 20, MouseButton.LEFT, Modifiers.NONE));
            assertFalse(ui.blocksPointer(150, 20));
            assertEquals(0, actions[0]);

            boolean hostPressed = !ui.blocksPointer(150, 20);
            ui.handle(new PointerPressed(150, 20, MouseButton.LEFT, Modifiers.NONE));
            assertTrue(hostPressed);
            assertTrue(ui.blocksPointer(20, 20));
            ui.handle(new PointerReleased(20, 20, MouseButton.LEFT, Modifiers.NONE));
            assertEquals(0, actions[0]);

            queue.pointerPressed(20, 20, MouseButton.LEFT, Modifiers.NONE);
            queue.pointerScrolled(20, 20, 0, 1);
            assertFalse(ui.blocksPointer(150, 20));
            ui.update(0);
            assertTrue(ui.blocksPointer(150, 20));
            assertSame(button, ui.focused());
            queue.pointerReleased(20, 20, MouseButton.LEFT, Modifiers.NONE);
            queue.keyPressed(Key.ENTER, Modifiers.NONE, false);
            ui.update(0);
            assertEquals(2, actions[0]);
        }
    }
}
