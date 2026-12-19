package com.lixui.widget;

import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.event.KeyPressed;
import com.lixui.input.event.KeyReleased;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.Input;
import com.lixui.widget.overlay.ContextMenu;
import com.lixui.widget.overlay.ModalDialog;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandTest {
    @Test
    void sharesStateAndActionAcrossButtonMenuAndShortcut() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            AtomicInteger calls = new AtomicInteger();
            Command save = ui.commands().register("save", calls::incrementAndGet);
            Button button = new Button("Local");
            button.setCommand(save);
            ContextMenu.Item item = new ContextMenu.Item("");
            item.setCommand(save);
            save.setLabel("Save");
            KeyChord chord = KeyChord.ctrl(Key.S);
            save.setShortcut(chord);
            assertEquals("Save", button.text());
            assertEquals("Save", item.label());
            assertEquals("Ctrl+S", item.shortcut());
            button.click();
            item.action().run();
            assertFalse(ui.processInput(new KeyPressed(Key.S, Modifiers.NONE, false)));
            KeyPressed key = new KeyPressed(Key.S, chord.modifiers(), false);
            assertTrue(ui.processInput(key));
            assertTrue(ui.processInput(new KeyPressed(Key.S, chord.modifiers(), true)));
            assertTrue(ui.processInput(new KeyReleased(Key.S, chord.modifiers())));
            assertEquals(3, calls.get());
            save.setEnabled(false);
            assertFalse(button.isEnabled());
            assertFalse(item.isEnabled());
            button.click();
            item.action().run();
            assertFalse(ui.processInput(key));
            assertEquals(3, calls.get());
            button.setCommand(null);
            assertTrue(button.isEnabled());
            assertEquals("Local", button.text());
        }
    }

    @Test
    void protectsEditorsAndModalDialogsAndRejectsConflicts() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            AtomicInteger calls = new AtomicInteger();
            Command first = ui.commands().register("first", calls::incrementAndGet);
            Command second = ui.commands().register("second", calls::incrementAndGet);
            KeyChord chord = KeyChord.ctrl(Key.S);
            first.setShortcut(chord);
            assertThrows(IllegalArgumentException.class, () -> second.setShortcut(chord));
            assertTrue(ui.commands().unregister("first"));
            second.setShortcut(chord);
            Input editor = new Input();
            ui.add(editor);
            ui.focus(editor);
            KeyPressed key = new KeyPressed(Key.S, chord.modifiers(), false);
            assertTrue(ui.processInput(key));
            assertEquals(0, calls.get());
            ui.remove(editor);
            new ModalDialog().show(ui.context());
            assertTrue(ui.processInput(key));
            assertEquals(0, calls.get());
        }
    }
}
