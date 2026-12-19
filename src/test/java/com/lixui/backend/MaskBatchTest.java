package com.lixui.backend;

import com.lixui.geometry.Rect;
import com.lixui.geometry.Transform;
import com.lixui.graphics.Color;
import com.lixui.graphics.Paint;
import com.lixui.render.command.RectContourCommand;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.DrawList;
import com.lixui.render.MeshVertex;
import com.lixui.render.Texture;
import com.lixui.render.Viewport;
import com.lixui.widget.testsupport.TestTexture;
import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MaskBatchTest {
    @Test
    void largeOutlineOmitsInteriorAndKeepsOriginalShaderCoordinates() {
        Rect bounds = new Rect(0, 0, 1000, 500);
        List<DrawCommand> commands = List.of(new RectContourCommand(bounds, 12, 4, Paint.solid(Color.WHITE),
                bounds, Transform.IDENTITY));
        FloatBuffer buffer = FloatBuffer.allocate(DrawBatch.requiredFloats(commands));
        List<DrawBatch<Texture>> batches = new ArrayList<>();
        DrawBatch.collect(commands, new Viewport(1000, 500, 1000, 500), new TestTexture(1, 1),
                value -> value, buffer, batches);
        assertEquals(24, batches.getFirst().vertexCount());
        double area = 0;
        int stride = DrawBatch.FLOATS_PER_VERTEX;
        for (int i = 0; i < buffer.position(); i += stride * 6) {
            assertEquals(buffer.get(i) - 500, buffer.get(i + 2));
            assertEquals(-500, buffer.get(i + 4));
            assertEquals(4, buffer.get(i + 11));
            area += (buffer.get(i + 2 * stride) - buffer.get(i))
                    * (buffer.get(i + 2 * stride + 1) - buffer.get(i + 1));
        }
        assertEquals(1002 * 502 - 972 * 472, area);
    }

    @Test
    void packsEachRectangleIntoOneRecordWithoutChangingStencilGeometry() {
        Rect bounds = new Rect(0, 0, 100, 100);
        DrawList list = new DrawList(bounds);
        Texture texture = new TestTexture(1, 1);
        list.pushMask(texture, bounds, new Rect(0, 0, 1, 1));
        for (int i = 0; i < 50; i++) {
            list.rect(bounds, Color.WHITE);
        }
        list.popMask();
        FloatBuffer buffer = FloatBuffer.allocate(DrawBatch.requiredFloats(list.commands()));
        List<DrawBatch<Texture>> batches = new ArrayList<>();
        DrawBatch.collect(list.commands(), new Viewport(100, 100, 100, 100), texture,
                value -> value, buffer, batches, true);
        assertEquals(56 * DrawBatch.FLOATS_PER_VERTEX, buffer.position());
        assertEquals(3, batches.size());
        assertEquals(50, batches.get(1).vertexCount());
        assertEquals(0, batches.getLast().firstVertex());
    }

    @Test
    void sharesActiveGeometryAndClipsDrawsToTheVisibleIntersection() {
        Rect screen = new Rect(0, 0, 100, 100);
        DrawList list = new DrawList(screen);
        List<MeshVertex> triangle = List.of(new MeshVertex(10, 10, Color.WHITE),
                new MeshVertex(20, 10, Color.WHITE), new MeshVertex(10, 20, Color.WHITE));
        Texture texture = new TestTexture(1, 1);
        list.pushMask(triangle);
        list.pushMask(texture, new Rect(15, 5, 40, 40), new Rect(0, 0, 1, 1));
        list.pushMask(triangle);
        list.pushMask(texture, new Rect(60, 60, 10, 10), new Rect(0, 0, 1, 1));
        list.rect(screen, Color.BLACK);
        list.popMask();
        list.rect(screen, Color.WHITE);
        list.popMask();
        list.popMask();
        list.popMask();
        FloatBuffer buffer = FloatBuffer.allocate(DrawBatch.requiredFloats(list.commands()));
        List<DrawBatch<Texture>> batches = new ArrayList<>();
        DrawBatch.collect(list.commands(), new Viewport(100, 100, 100, 100), texture,
                value -> value, buffer, batches);
        assertEquals(15 * DrawBatch.FLOATS_PER_VERTEX, buffer.position());
        assertEquals(5, batches.size());
        assertEquals(new Rect(14, 9, 7, 12), batches.get(2).clip());
        assertEquals(2, batches.get(2).stencilRef());
        assertEquals(3, batches.get(3).firstVertex());
        assertEquals(0, batches.get(4).firstVertex());
    }
}
