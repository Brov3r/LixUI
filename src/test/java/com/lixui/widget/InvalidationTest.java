package com.lixui.widget;

import com.lixui.geometry.Rect;
import com.lixui.geometry.Size;
import com.lixui.graphics.Color;
import com.lixui.input.InputState;
import com.lixui.render.RenderManager;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class InvalidationTest {
    @Test
    void changingReturnedDimensionsCannotBypassConstraintsOrCorruptCachedMeasurements() {
        Probe probe = new Probe();
        probe.setMeasureCached(true);
        LayoutConstraints limits = LayoutConstraints.loose(40, 80);

        probe.measure(limits).set(100, 1);
        Size cached = probe.measure(limits);
        assertEquals(40, cached.width());
        assertEquals(50, cached.height());
        cached.setHeight(2);
        assertEquals(50, probe.measure(limits).height());
        assertEquals(1, probe.measures);
    }

    @Test
    void subtreeReplaySkipsGrandchildrenUntilTheyChange() {
        TestBackend backend = new TestBackend();
        try (WidgetManager ui = new WidgetManager(new InputState(), backend)) {
            ui.resize(TestViewports.LOGICAL);
            Probe root = new Probe();
            root.setSize(100, 100);
            root.setSubtreeCached(true);
            Probe branch = new Probe();
            branch.setSize(80, 80);
            Probe leaf = new Probe();
            leaf.setSize(10, 10);
            ui.add(root.add(branch.add(leaf)));
            ui.render();
            var original = backend.lastDrawList().commands().getLast();
            ui.render();
            assertSame(original, backend.lastDrawList().commands().getLast());
            assertEquals(1, leaf.paints);
            leaf.invalidatePaint();
            ui.render();
            assertEquals(2, root.paints);
            assertEquals(2, leaf.paints);
            leaf.setVisible(false);
            ui.render();
            assertEquals(2, backend.lastCommandCount());
            branch.remove(leaf);
            ui.render();
            assertEquals(4, branch.paints);
        }
    }

    @Test
    void replaysDrawingAndKeepsMeasurementAcrossArrangementChanges() {
        TestBackend backend = new TestBackend();
        try (WidgetManager ui = new WidgetManager(new InputState(), backend)) {
            ui.resize(TestViewports.HIDPI);
            Probe root = new Probe();
            root.setAutoSize(true);
            root.setMeasureCached(true);
            root.setLayoutCached(true);
            root.setPaintCached(true);
            Probe child = new Probe();
            child.setSize(10, 10);
            root.add(child);
            ui.add(root);
            ui.render();
            var first = backend.lastDrawList().commands().getFirst();
            ui.render();
            assertSame(first, backend.lastDrawList().commands().getFirst());
            assertEquals(2, backend.lastCommandCount());
            assertEquals(2, child.paints);
            root.invalidatePaint();
            ui.render();
            root.invalidateTransform();
            ui.render();
            assertEquals(3, root.paints);
            assertEquals(1, root.layouts);
            child.invalidateLayout();
            ui.render();
            assertEquals(2, root.layouts);
            assertEquals(1, root.measures);
            child.invalidateMeasure();
            ui.render();
            assertEquals(2, root.measures);
            assertEquals(3, root.layouts);
        }
    }

    @Test
    void refreshesChildRecordingWhenAncestorMovesOrClipChanges() {
        try (WidgetManager ui = new WidgetManager(new InputState(), new TestBackend())) {
            ui.resize(TestViewports.HIDPI);
            Panel parent = new Panel();
            parent.setSize(50, 50);
            parent.setClipToBounds(true);
            Probe probe = new Probe();
            probe.setPaintCached(true);
            probe.setSize(30, 30);
            ui.add(parent.add(probe));
            ui.render();
            parent.setPosition(5, 5);
            ui.render();
            parent.setSize(20, 20);
            ui.render();
            assertEquals(3, probe.paints);
        }
    }

    private static final class Probe extends Widget {
        private int measures;
        private int layouts;
        private int paints;

        /**
         * Counts natural size requests.
         *
         * @param constraints available area
         * @return fixed natural dimensions
         */
        @Override
        protected Size onMeasure(LayoutConstraints constraints) {
            measures++;
            return new Size(50, 50);
        }

        /** Counts arrangements and lays out any children. */
        @Override
        protected void onLayout() {
            layouts++;
            super.onLayout();
        }

        /**
         * Emits one recognizable primitive.
         *
         * @param renderer frame recorder
         * @param frame current timing
         */
        @Override
        protected void onDraw(RenderManager renderer, FrameInfo frame) {
            paints++;
            renderer.rect(new Rect(0, 0, 5, 5), Color.WHITE);
        }
    }
}
