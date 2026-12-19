package com.lixui.widget;

import com.lixui.Subscription;
import com.lixui.binding.Property;
import com.lixui.input.InputState;
import com.lixui.widget.control.CheckBox;
import com.lixui.widget.control.Input;
import com.lixui.widget.control.Label;
import com.lixui.widget.control.Slider;
import com.lixui.widget.testsupport.TestBackend;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BindingTest {
    @Test
    void followsEditsAndSuspendsWholeSubtreeUntilReattached() {
        Property<Float> volume = Property.of(0.8f);
        Label label = new Label();
        Slider slider = new Slider();
        slider.setRange(0, 1);
        slider.bindValue(volume);
        label.bindText(volume.map(v -> "Volume: " + v));
        assertEquals(0.8f, slider.value());
        Panel panel = new Panel();
        panel.add(slider);
        panel.add(label);
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.add(panel);
            slider.setValue(0.5f);
            assertEquals("Volume: 0.5", label.text());
            ui.remove(panel);
            volume.set(0.2f);
            slider.setValue(1);
            assertEquals(0.2f, volume.get());
            assertEquals("Volume: 0.5", label.text());
            ui.add(panel);
            assertEquals(0.2f, slider.value());
            assertEquals("Volume: 0.2", label.text());
        }
        volume.set(0.9f);
        assertEquals("Volume: 0.2", label.text());
    }

    @Test
    void removingAnUnmanagedSubtreeAlsoReleasesItsModelSubscriptions() {
        Panel parent = new Panel();
        Panel group = new Panel();
        Label label = new Label();
        Property<String> title = Property.of("title");
        label.bindText(title);
        parent.add(group.add(label));
        parent.remove(group);
        title.set("changed");
        assertEquals("title", label.text());
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.add(group);
            assertEquals("changed", label.text());
        }
    }

    @Test
    void replacesBindingsAndClosesOnlyTheOriginalSlot() {
        Input input = new Input();
        Property<String> first = Property.of("one");
        Property<String> second = Property.of("two");
        Subscription old = input.bindText(first);
        input.bindText(second);
        old.close();
        first.set("ignored");
        assertEquals("two", input.text());
        input.setText("edited");
        assertEquals("edited", second.get());
        CheckBox box = new CheckBox();
        Property<Boolean> checked = Property.of(false);
        box.bindChecked(checked);
        box.setChecked(true);
        assertTrue(checked.get());
    }

    @Test
    void breaksFeedbackCyclesAndReleasesBothDirections() {
        Property<Integer> left = Property.of(1);
        Property<Integer> right = Property.of(2);
        Subscription link = left.bindBidirectional(right);
        assertEquals(2, left.get());
        left.set(3);
        assertEquals(3, right.get());
        link.close();
        right.set(4);
        assertEquals(3, left.get());
        left.bind(right.map(value -> value + 1));
        right.bind(left.map(value -> value + 1));
        left.set(8);
        assertEquals(9, right.get());
        assertEquals(8, left.get());
    }
}
