package com.lixui.demo;

import com.lixui.input.InputState;
import com.lixui.platform.UiPlatform;
import com.lixui.render.Viewport;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.MaskBeginCommand;
import com.lixui.render.command.MaskEndCommand;
import com.lixui.render.command.MaskTextureBeginCommand;
import com.lixui.render.command.MaskTextureEndCommand;
import com.lixui.widget.testsupport.TestBackend;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StressContentTest {
    @Test
    void interactiveSceneDrawsDeepBalancedMasksAndReleasesItsTextures() {
        TestBackend backend = new TestBackend();
        InputState input = new InputState();
        try (DemoWidgetScene scene = new DemoWidgetScene(input, backend, UiPlatform.NONE)) {
            scene.enableInteractiveStress();
            scene.resize(new Viewport(1280, 720, 1280, 720));
            input.pointerMoved(1100, 560);
            scene.update(0.01f);
            scene.render();

            int depth = 0;
            int maximum = 0;
            int textures = 0;
            for (DrawCommand command : backend.lastDrawList().commands()) {
                if (command instanceof MaskTextureBeginCommand) {
                    textures++;
                    depth++;
                } else if (command instanceof MaskBeginCommand) {
                    depth++;
                } else if (command instanceof MaskEndCommand || command instanceof MaskTextureEndCommand) {
                    depth--;
                }
                assertTrue(depth >= 0);
                maximum = Math.max(maximum, depth);
            }
            assertEquals(0, depth);
            assertTrue(maximum >= 300);
            assertTrue(textures >= 138);
        }
        assertEquals(backend.created().size(), backend.destroyed().size());
    }
}
