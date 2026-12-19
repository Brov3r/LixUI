package com.lixui.widget;

import com.lixui.geometry.Rect;
import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.PointerPressed;
import com.lixui.input.event.PointerReleased;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.CheckBox;
import com.lixui.widget.control.Keybind;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostInputTest {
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
