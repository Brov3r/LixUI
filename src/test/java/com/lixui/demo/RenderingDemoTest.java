package com.lixui.demo;

import com.lixui.geometry.Rect;
import com.lixui.input.InputState;
import com.lixui.render.command.BlurCommand;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.ImageCommand;
import com.lixui.render.command.RoundedRectCommand;
import com.lixui.text.SystemFonts;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.Slider;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestTexture;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderingDemoTest {
    @Test
    void controlsDriveTheFiltersAndGridReplaysUntilInvalidated() {
        TestBackend backend = new TestBackend();
        try (WidgetManager ui = new WidgetManager(new InputState(), backend)) {
            ui.resize(TestViewports.LOGICAL);
            ui.setDefaultFont(ui.context().createFont(SystemFonts.findDefault().orElseThrow(), 16));
            RenderingDemo demo = new RenderingDemo();
            TestTexture icon = new TestTexture(32, 32);
            demo.setIcon(icon);
            DemoScrollPage page = (DemoScrollPage) demo.page(ui);
            page.setBounds(new Rect(0, 0, 580, 420));
            ui.add(page);
            ui.update(0.01f);
            ui.render();
            Slider zoom = (Slider) page.content().children().get(1).children().getLast();
            zoom.setValue(2.125f);
            ui.render();
            ImageCommand scaled = backend.lastDrawList().commands().stream()
                    .filter(ImageCommand.class::isInstance).map(ImageCommand.class::cast)
                    .filter(image -> image.texture() == icon).findFirst().orElseThrow();
            assertEquals(2.125f, scaled.transform().m00());
            page.setScroll(0, Float.MAX_VALUE);
            Slider sigma = (Slider) page.content().children().get(6).children().getLast();
            sigma.setValue(3);
            ui.render();
            var commands = backend.lastDrawList().commands();
            var filters = commands.stream().filter(BlurCommand.class::isInstance)
                    .map(BlurCommand.class::cast).toList();
            assertEquals(3, filters.size());
            assertEquals(3, filters.getFirst().sigma());
            assertEquals(6, filters.get(1).sigma());
            DrawCommand tile = firstTile(backend);
            ui.render();
            assertSame(tile, firstTile(backend));
            Button change = (Button) page.content().children().get(10).children().getLast();
            change.action().run();
            ui.render();
            assertNotEquals(tile.color(), firstTile(backend).color());
            ui.commands().get("demo.render.reset").run();
            assertEquals(2, sigma.value());
            assertEquals(1.5f, zoom.value());
        }
        assertEquals(backend.created().size(), backend.destroyed().size());
        assertTrue(backend.destroyed().containsAll(backend.created()));
    }

    private static DrawCommand firstTile(TestBackend backend) {
        return backend.lastDrawList().commands().stream().filter(RoundedRectCommand.class::isInstance)
                .filter(command -> command.bounds().height() == 11).findFirst().orElseThrow();
    }
}
