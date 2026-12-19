package com.lixui.widget;

import com.lixui.geometry.Rect;
import com.lixui.input.InputState;
import com.lixui.render.RenderManager;
import com.lixui.widget.container.ScrollPanel;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class VirtualContainerTest {
    @Test
    void scrollsThroughRetainedSubtreesWithoutUpdatingOffscreenDescendants() {
        try (WidgetManager manager = new WidgetManager(new InputState(), new TestBackend())) {
            manager.resize(TestViewports.LOGICAL);
            ScrollPanel scroll = new ScrollPanel();
            scroll.setBounds(new Rect(30, 20, 100, 40));
            Widget rows = new Widget() { };
            rows.setVirtualized(true);
            rows.setBounds(new Rect(0, 0, 100, 40000));
            Probe first = new Probe();
            Probe last = new Probe();
            for (int i = 0; i < 1000; i++) {
                Widget row = new Widget() { };
                row.setBounds(new Rect(0, i * 40, 100, 40));
                row.add(i == 0 ? first : i == 999 ? last : new Probe());
                rows.add(row);
            }
            scroll.setContent(rows);
            scroll.setLayoutCached(true);
            manager.add(scroll);
            manager.layout();
            manager.focus(first);
            manager.update(0);
            manager.render();
            assertEquals(1, first.updates);
            assertEquals(0, last.updates);
            scroll.setScroll(0, 39960);
            manager.update(0);
            manager.render();
            assertEquals(1, first.updates);
            assertEquals(1, first.draws);
            assertEquals(1, last.updates);
            assertEquals(1, last.draws);
            assertSame(first, manager.focused());
            assertSame(manager.context(), first.context());
        }
    }

    @Test
    void handlesOverlappingUnorderedChildrenAndBoundsChanges() {
        try (WidgetManager manager = new WidgetManager(new InputState(), new TestBackend())) {
            manager.resize(TestViewports.LOGICAL);
            Widget root = new Widget() { };
            root.setBounds(new Rect(10, 10, 60, 60));
            root.setClipToBounds(true);
            root.setVirtualized(true);
            Probe far = new Probe();
            far.setPosition(90, 90);
            Probe front = new Probe();
            root.add(far).add(front);
            manager.add(root);
            manager.layout();
            manager.update(0);
            assertEquals(0, far.updates);
            far.setPosition(5, 5);
            manager.update(0);
            assertEquals(1, far.updates);
            assertSame(front, root.hitTest(6, 6));
            far.setPosition(90, 90);
            root.setVirtualized(false);
            manager.update(0);
            assertEquals(2, far.updates);
        }
    }

    private static final class Probe extends Widget {
        private int updates;
        private int draws;

        Probe() {
            setBounds(new Rect(0, 0, 20, 20));
            setFocusable(true);
        }

        /** Counts visible updates.
         * @param frame current timing
         */
        @Override
        protected void onUpdate(FrameInfo frame) {
            updates++;
        }

        /** Counts visible draws.
         * @param renderer active drawing manager
         * @param frame current timing
         */
        @Override
        protected void onDraw(RenderManager renderer, FrameInfo frame) {
            draws++;
        }
    }
}
