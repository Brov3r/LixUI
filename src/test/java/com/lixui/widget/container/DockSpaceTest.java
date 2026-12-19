package com.lixui.widget.container;

import com.lixui.geometry.Rect;
import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.KeyPressed;
import com.lixui.input.event.PointerMoved;
import com.lixui.input.event.PointerPressed;
import com.lixui.input.event.PointerReleased;
import com.lixui.widget.Panel;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.control.Input;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DockSpaceTest {
    @Test
    void restoresFloatingAndDockedGroupsByStableIdAcrossWorkspaces() {
        DockSpace source = new DockSpace();
        Panel a = new Panel();
        Panel b = new Panel();
        Panel c = new Panel();
        source.addPanel("a", "Files", a);
        source.addPanel("b", "Code", b);
        source.addPanel("c", "Output", c);
        source.dock(a, b, DockSpace.Side.LEFT);
        source.setDividerPosition(a, 0.3f);
        source.floatPanel(c, new Rect(10, 15, 290, 200));
        DockLayout layout = source.saveLayout();
        DockSpace restored = new DockSpace();
        Panel output = new Panel();
        restored.addPanel("c", "Console", output);
        assertThrows(IllegalArgumentException.class, () -> restored.restoreLayout(layout));
        Panel editor = new Panel();
        restored.addPanel("b", "Editor", editor);
        restored.addPanel("a", "Project", new Panel());
        restored.restoreLayout(layout);
        assertEquals(layout, restored.saveLayout());
        restored.dock(output, editor, DockSpace.Side.CENTER);
        assertTrue(restored.saveLayout().floating().isEmpty());
        assertSame(editor.parent(), output.parent());
    }

    @Test
    void shiftDragFloatsAndDraggingBackRestoresAnEmptyWorkspace() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.LOGICAL);
            DockSpace dock = new DockSpace();
            dock.setSize(760, 500);
            Panel panel = new Panel();
            dock.addPanel("Content", panel);
            ui.add(dock);
            ui.layout();
            ui.processInput(new PointerPressed(15, 15, MouseButton.LEFT, new Modifiers(true, false, false, false)));
            ui.handle(new PointerMoved(250, 150));
            release(ui, 250, 150);
            ui.render();
            assertEquals(1, dock.saveLayout().floating().size());
            float x = panel.parent().absolutePosition().x() + 15;
            float y = panel.parent().absolutePosition().y() + 15;
            press(ui, x, y);
            ui.handle(new PointerMoved(100, 100));
            release(ui, 100, 100);
            ui.render();
            assertTrue(dock.saveLayout().floating().isEmpty());
            assertEquals(760, panel.bounds().width());
        }
    }

    @Test
    void splitsNestedGroupsCollapsesEmptyBranchesAndPreservesContent() {
        DockSpace dock = new DockSpace();
        Input editor = new Input("draft");
        Panel files = new Panel();
        Panel output = new Panel();
        dock.addPanel("Editor", editor);
        dock.addPanel("Files", files);
        dock.addPanel("Output", output);
        dock.dock(files, editor, DockSpace.Side.LEFT);
        dock.setDividerPosition(files, 0.25f);
        dock.dock(output, editor, DockSpace.Side.BOTTOM);
        Rect bounds = new Rect(0, 0, 606, 406);
        dock.layout(bounds);
        assertEquals(150, files.bounds().width());
        assertEquals(450, editor.bounds().width());
        assertEquals(170, output.bounds().height());
        assertTrue(output.absolutePosition().y() > editor.absolutePosition().y());
        assertThrows(IllegalArgumentException.class, () -> dock.dock(files, new Panel(), DockSpace.Side.TOP));
        dock.dock(editor, files, DockSpace.Side.CENTER);
        dock.layout(bounds);
        assertSame(files.parent(), editor.parent());
        assertFalse(files.isVisible());
        assertTrue(editor.isVisible());
        assertEquals(376, output.bounds().height());
        assertTrue(dock.removePanel(output));
        assertFalse(dock.removePanel(output));
        assertNull(output.parent());
        dock.layout(bounds);
        assertEquals(606, editor.bounds().width());
        assertEquals("draft", editor.text());
        dock.selectPanel(files);
        assertFalse(editor.isVisible());
        assertTrue(files.isVisible());
    }

    @Test
    void dragsTabsAcrossDividersCancelsWithEscapeAndJoinsAtCenter() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            DockSpace dock = new DockSpace();
            dock.setBounds(new Rect(60, 40, 606, 400));
            Panel a = new Panel();
            Panel b = new Panel();
            dock.addPanel("A", a);
            dock.addPanel("B", b);
            ui.add(dock);
            ui.layout();
            press(ui, 75, 55);
            ui.handle(new PointerMoved(650, 200));
            assertTrue(ui.context().isDragging());
            ui.render();
            assertTrue(ui.context().dragSession().isAccepted());
            ui.handle(new KeyPressed(Key.ESCAPE, Modifiers.NONE, false));
            release(ui, 650, 200);
            assertFalse(ui.context().isDragging());
            assertSame(a.parent(), b.parent());
            press(ui, 75, 55);
            ui.handle(new PointerMoved(650, 200));
            release(ui, 650, 200);
            ui.layout();
            assertNotSame(a.parent(), b.parent());
            assertEquals(366, a.absolutePosition().x());
            assertEquals(300, a.bounds().width());
            press(ui, 363, 200);
            ui.handle(new PointerMoved(313, 200));
            release(ui, 313, 200);
            ui.layout();
            assertEquals(350, a.bounds().width(), 0.01f);
            press(ui, 335, 55);
            ui.handle(new PointerMoved(185, 225));
            release(ui, 185, 225);
            ui.render();
            assertSame(a.parent(), b.parent());
            assertTrue(a.isVisible());
            assertFalse(b.isVisible());
            assertEquals(606, a.bounds().width());
            assertFalse(ui.context().isDragging());
        }
    }

    private static void press(WidgetManager ui, float x, float y) {
        assertTrue(ui.processInput(new PointerPressed(x, y, MouseButton.LEFT, Modifiers.NONE)));
    }

    private static void release(WidgetManager ui, float x, float y) {
        assertTrue(ui.processInput(new PointerReleased(x, y, MouseButton.LEFT, Modifiers.NONE)));
    }
}
