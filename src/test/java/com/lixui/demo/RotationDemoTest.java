package com.lixui.demo;

import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.input.InputState;
import com.lixui.render.command.ImageCommand;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.CheckBox;
import com.lixui.widget.control.Slider;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestTexture;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class RotationDemoTest {
    @Test
    void manualAxisPausesMotionAndResetRestoresTheFrontFace() {
        TestBackend backend = new TestBackend();
        try (WidgetManager ui = new WidgetManager(new InputState(), backend)) {
            ui.resize(TestViewports.LOGICAL);
            RotationDemo rotation = new RotationDemo();
            rotation.setIcon(new TestTexture(48, 48));
            DemoScrollPage page = (DemoScrollPage) rotation.page();
            page.setBounds(new Rect(0, 0, 580, 434));
            ui.add(page);
            ui.update(0.5f);
            ui.render();
            assertNotEquals(0, pose(backend).m01());
            var rows = page.content().children();
            var controls = rows.get(4).children();
            ((Slider) rows.get(1).children().getLast()).setValue(45);
            assertFalse(((CheckBox) controls.getFirst()).isChecked());
            ((Button) controls.getLast()).action().run();
            ui.render();
            assertEquals(1, pose(backend).m00());
            assertEquals(1, pose(backend).m11());
            assertEquals(0, pose(backend).m01());
        }
    }

    private static Transform pose(TestBackend backend) {
        return backend.lastDrawList().commands().stream().filter(ImageCommand.class::isInstance)
                .map(ImageCommand.class::cast).filter(image -> image.bounds().width() == 48)
                .findFirst().orElseThrow().transform();
    }
}
