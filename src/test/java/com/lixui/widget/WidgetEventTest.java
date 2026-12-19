package com.lixui.widget;

import com.lixui.Subscription;
import com.lixui.input.InputState;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.PointerPressed;
import com.lixui.input.event.PointerReleased;
import com.lixui.input.event.PointerScrolled;
import com.lixui.widget.container.VirtualList;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.CheckBox;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WidgetEventTest {
    @Test
    void routesBeforeDefaultAndAllowsSelectiveUnsubscription() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            Panel parent = new Panel();
            parent.setSize(100, 100);
            Button button = new Button();
            button.setSize(60, 30);
            ui.add(parent.add(button));
            ui.layout();
            List<String> calls = new ArrayList<>();
            parent.onCapture(ClickEvent.class, event -> {
                assertSame(parent, event.currentTarget());
                assertSame(button, event.target());
                calls.add(event.phase().name());
            });
            button.on(ClickEvent.class, event -> calls.add(event.phase().name()));
            Subscription stop = button.on(ClickEvent.class, WidgetEvent::consume);
            parent.on(ClickEvent.class, event -> calls.add(event.phase().name()));
            button.setOnAction(() -> calls.add("default"));
            click(ui);
            assertEquals(List.of("CAPTURE", "TARGET"), calls);
            stop.close();
            stop.close();
            calls.clear();
            click(ui);
            assertEquals(List.of("CAPTURE", "TARGET", "BUBBLE", "default"), calls);
            parent.onCapture(WidgetInputEvent.class, event -> {
                if (event.input() instanceof PointerScrolled) {
                    event.consume();
                }
            });
            assertTrue(ui.processInput(new PointerScrolled(10, 10, 0, 0.125f)));
            parent.onCapture(ClickEvent.class, event -> parent.remove(button));
            calls.clear();
            click(ui);
            assertEquals(List.of("CAPTURE"), calls);
        }
    }

    @Test
    void reportsCommittedValuesOnceAlongsideExistingCallbacks() {
        CheckBox box = new CheckBox();
        List<Object> changes = new ArrayList<>();
        box.on(ValueChangedEvent.class, event -> changes.add(event.value()));
        box.setOnChange(value -> changes.add("legacy"));
        box.setChecked(true);
        box.setChecked(true);
        assertEquals(List.of(true, "legacy"), changes);
    }

    @Test
    void closingAnotherListenerDuringDispatchPreventsItsCallback() {
        CheckBox box = new CheckBox();
        List<Object> changes = new ArrayList<>();
        Subscription[] later = new Subscription[1];
        box.on(ValueChangedEvent.class, event -> {
            changes.add(event.value());
            later[0].close();
        });
        later[0] = box.on(ValueChangedEvent.class, event -> changes.add("removed"));
        box.on(ValueChangedEvent.class, event -> changes.add("remaining"));
        box.setChecked(true);
        assertEquals(List.of(true, "remaining"), changes);
    }

    @Test
    void selectionSnapshotsReachParentsAndExistingCallbacksIndependently() {
        Panel parent = new Panel();
        VirtualList list = new VirtualList();
        list.setItemCount(100);
        list.setSelectionMode(VirtualList.SelectionMode.SINGLE);
        parent.add(list);
        List<Object> changes = new ArrayList<>();
        parent.on(ValueChangedEvent.class, event -> {
            assertSame(list, event.target());
            changes.add(event.value());
            event.consume();
        });
        list.setSelectionListener(changes::add);
        list.setSelectedIndices(List.of(15));
        list.setSelectedIndices(List.of(42));
        assertEquals(List.of(List.of(15), List.of(15), List.of(42), List.of(42)), changes);
    }

    private static void click(WidgetManager ui) {
        ui.handle(new PointerPressed(10, 10, MouseButton.LEFT, Modifiers.NONE));
        ui.handle(new PointerReleased(10, 10, MouseButton.LEFT, Modifiers.NONE));
    }
}
