package com.lixui.demo;

import com.lixui.input.InputState;
import com.lixui.platform.UiPlatform;
import com.lixui.render.Viewport;
import com.lixui.widget.Widget;
import com.lixui.widget.container.DockSpace;
import com.lixui.widget.container.TabPanel;
import com.lixui.widget.container.VirtualList;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.InputCode;
import com.lixui.widget.testsupport.TestBackend;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DemoSceneStructureTest {
    @Test
    void exercisesEditorListAndDockControlsInTheDemoWindow() throws Exception {
        try (DemoWidgetScene scene = new DemoWidgetScene(new InputState(), new TestBackend(), UiPlatform.NONE)) {
            scene.resize(new Viewport(1280, 720, 1280, 720));
            TabPanel tabs = (TabPanel) field(scene, "outerTabs");
            Widget editor = open(scene, tabs, "Inputs", "Code");
            InputCode code = find(editor, InputCode.class, "");
            assertTrue(code.bounds().height() > 80);
            find(editor, Button.class, "Replace all").action().run();
            assertTrue(code.rawText().contains("RESULT"));
            Widget page = open(scene, tabs, "Data", "Virtual list");
            VirtualList list = find(page, VirtualList.class, "");
            list.setSelectedIndices(List.of(5));
            find(page, Button.class, "Reverse").action().run();
            assertEquals(List.of(list.itemCount() - 6), list.selectedIndices());
            find(page, Button.class, "Mark selected").action().run();
            scene.render();
            open(scene, tabs, "Data", "Tree");
            open(scene, tabs, "Data", "Tables");
            open(scene, tabs, "Forms", "Form");
            Widget workspace = open(scene, tabs, "Structure", "DockSpace");
            DockSpace dock = find(workspace, DockSpace.class, "");
            var original = dock.saveLayout();
            find(workspace, Button.class, "Save layout").action().run();
            find(workspace, Button.class, "Float notes").action().run();
            scene.render();
            assertEquals(1, dock.saveLayout().floating().size());
            find(workspace, Button.class, "Restore").action().run();
            scene.render();
            assertEquals(original, dock.saveLayout());
        }
    }

    private static Widget open(DemoWidgetScene scene, TabPanel tabs, String group, String page) {
        tabs.select(tabs.tabs().stream().filter(tab -> tab.title().equals(group)).findFirst().orElseThrow());
        TabPanel inner = (TabPanel) tabs.selected().content();
        inner.select(inner.tabs().stream().filter(tab -> tab.title().equals(page)).findFirst().orElseThrow());
        scene.update(1f / 60);
        scene.render();
        return inner.selected().content();
    }

    private static <T extends Widget> T find(Widget root, Class<T> type, String title) {
        if (type.isInstance(root) && (!(root instanceof Button button) || title.equals(button.text()))) {
            return type.cast(root);
        }
        for (Widget child : root.children()) {
            T found = find(child, type, title);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    @Test
    void benchmarkIsTheSecondTopLevelTabAndTheEightGroupsRemain() throws Exception {
        TestBackend backend = new TestBackend();
        try (DemoWidgetScene scene = new DemoWidgetScene(new InputState(), backend,
                UiPlatform.NONE)) {
            scene.resize(new Viewport(620, 560, 620, 560));
            TabPanel outerTabs = (TabPanel) field(scene, "outerTabs");
            assertEquals(List.of("Basics", "Benchmark", "Inputs", "Forms", "Data", "Feedback",
                            "Navigation", "Overlays", "Structure"),
                    outerTabs.tabs().stream().map(TabPanel.Tab::title).toList());

            outerTabs.select(1);
            scene.update(1f / 60f);
            scene.render();

            DemoScrollPage benchmarkScroll = assertInstanceOf(DemoScrollPage.class,
                    outerTabs.tabs().get(1).content());
            BenchmarkDemoPage benchmarkPage = assertInstanceOf(BenchmarkDemoPage.class,
                    benchmarkScroll.content());
            assertTrue(benchmarkPage.bounds().height() > 0);
        }
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
