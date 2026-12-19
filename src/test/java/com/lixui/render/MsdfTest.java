package com.lixui.render;

import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.render.command.TextCommand;
import com.lixui.text.Font;
import com.lixui.text.SystemFonts;
import com.lixui.widget.testsupport.TestBackend;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MsdfTest {
    @Test
    void zoomReusesMultichannelPagesAcrossFramesAndRespectsBitmapOverride() {
        TestBackend backend = new TestBackend() {
            /**
             * Accepts distance fields for command inspection.
             *
             * @return true to exercise the MSDF path
             */
            @Override
            public boolean supportsMsdf() {
                return true;
            }
        };
        RenderManager renderer = new RenderManager(backend);
        renderer.resize(new Viewport(512, 512, 512, 512));
        renderer.setScaleAwareRasterization(true);
        Font font = renderer.uploadFont(Font.loadShaped(SystemFonts.findDefault().orElseThrow(), 16,
                List.of(), 1L << 20));
        Texture texture = null;
        for (float scale : new float[]{3, 5, 8}) {
            renderer.begin();
            renderer.withTransform(Transform.scaling(scale, scale), () -> renderer.text(font, "A", 0, 0, Color.WHITE));
            renderer.end();
            var text = (TextCommand) backend.lastDrawList().commands().getFirst();
            assertTrue(text.msdf());
            if (texture != null) {
                assertSame(texture, text.texture());
            }
            texture = text.texture();
        }
        assertEquals(2, backend.created().size());
        renderer.setMsdfEnabled(false);
        renderer.begin();
        renderer.withTransform(Transform.scaling(3, 3), () -> renderer.text(font, "A", 0, 0, Color.WHITE));
        renderer.end();
        assertFalse(((TextCommand) backend.lastDrawList().commands().getFirst()).msdf());
        renderer.destroyFont(font);
        assertEquals(3, backend.destroyed().size());
    }
}
