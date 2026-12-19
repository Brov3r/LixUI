package com.lixui.widget.control;

import com.lixui.geometry.Rect;
import com.lixui.graphics.Color;
import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.KeyPressed;
import com.lixui.input.event.PointerPressed;
import com.lixui.render.Viewport;
import com.lixui.render.command.RoundedRectCommand;
import com.lixui.render.command.TextCommand;
import com.lixui.text.Font;
import com.lixui.text.FontData;
import com.lixui.text.SystemFonts;
import com.lixui.theme.Theme;
import com.lixui.theme.WidgetState;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputCodeTest {
    @Test
    void foldsPreserveSourceOffsetsAndSearchRevealsHiddenText() {
        String raw = "{\n  \"}\";\n  value\n}\nnext";
        InputCode code = new InputCode(raw);
        assertTrue(code.toggleFold(0));
        assertEquals("{…}\nnext", code.displayText());
        assertEquals(raw, code.text());
        assertEquals(raw.indexOf("next"), code.rawIndexForDisplay(4));
        assertEquals(4, code.displayIndexForRaw(raw.indexOf("next")));
        assertTrue(code.findNext("value"));
        assertEquals(raw, code.displayText());
        assertEquals(raw.indexOf("value"), code.selectionStart());
        assertEquals(5, code.selectionEnd() - code.selectionStart());
    }

    @Test
    void completionAndReplacementRespectUndoAndDiagnosticLifetime() {
        InputCode code = new InputCode("widget wid");
        code.setCompletions(List.of("widget", "width"));
        assertEquals(List.of("widget", "width"), code.suggestions());
        assertTrue(code.complete("widget"));
        InputCode.Diagnostic error = new InputCode.Diagnostic(0, 6, "Unknown name", Color.WHITE);
        code.setDiagnostics(List.of(error));
        assertEquals(error, code.diagnosticAt(2));
        assertEquals(2, code.replaceAll("widget", "view"));
        assertEquals("view view", code.text());
        assertTrue(code.diagnosticAt(2) == null);
        code.onKeyPressed(Key.Z, new Modifiers(false, true, false, false), false);
        assertEquals("widget widget", code.text());
        code.setReadOnly(true);
        assertEquals(0, code.replaceAll("widget", "ignored"));
    }

    private static final Viewport VIEWPORT = TestViewports.LOGICAL;
    private static final Rect CODE_BOUNDS = new Rect(0, 0, 360, 200);

    @Test
    void drawsGutterAndDefaultSyntaxColors() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            Theme theme = manager.context().theme();
            InputCode code = new InputCode("class Foo {\n"
                    + "  @Deprecated\n"
                    + "  private static final int ANSWER = 42;\n"
                    + "  int value = 42; // note\n"
                    + "  String text = \"hi\";\n"
                    + "  void run() {\n"
                    + "    System.out.println(ANSWER);\n"
                    + "  }\n"
                    + "}");
            Color numberColor = Color.hex("#FF00FF");
            code.setLineNumberColor(numberColor);
            code.setCurrentLineNumberColor(numberColor);
            code.setBounds(CODE_BOUNDS);
            manager.add(code);

            manager.render();
            Set<Color> colors = textColors(backend);
            InputCode.SyntaxColors syntax = InputCode.SyntaxColors.defaults(theme);
            assertTrue(colors.contains(numberColor));
            assertTrue(colors.contains(syntax.keyword()));
            assertTrue(colors.contains(syntax.string()));
            assertTrue(colors.contains(syntax.number()));
            assertTrue(colors.contains(syntax.comment()));
            assertTrue(colors.contains(syntax.annotation()));
            assertTrue(colors.contains(syntax.type()));
            assertTrue(colors.contains(syntax.method()));
            assertTrue(colors.contains(syntax.constant()));
            assertTrue(colors.contains(syntax.operator()));

            code.setShowLineNumbers(false);
            manager.render();
            assertFalse(textColors(backend).contains(numberColor));

            code.setSyntaxHighlighting(false);
            manager.render();
            colors = textColors(backend);
            assertFalse(colors.contains(syntax.keyword()));
            assertFalse(colors.contains(syntax.string()));
            assertFalse(colors.contains(syntax.number()));
            assertFalse(colors.contains(syntax.comment()));
        }
    }

    @Test
    void leavesSpaceBetweenTheLineGutterAndCode() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("one\ntwo");
            Color numberColor = Color.hex("#FF00FF");
            code.setLineNumberColor(numberColor);
            code.setCurrentLineNumberColor(numberColor);
            code.setSyntaxHighlighting(false);
            code.setBounds(CODE_BOUNDS);
            manager.add(code);

            manager.render();

            float numberRight = Float.NEGATIVE_INFINITY;
            float codeLeft = Float.POSITIVE_INFINITY;
            for (TextCommand command : textCommands(backend)) {
                if (command.colors().contains(numberColor)) {
                    numberRight = Math.max(numberRight, command.bounds().right());
                } else {
                    codeLeft = Math.min(codeLeft, command.bounds().x());
                }
            }
            assertTrue(numberRight > Float.NEGATIVE_INFINITY, "Line numbers were not drawn.");
            assertTrue(codeLeft < Float.POSITIVE_INFINITY, "Code text was not drawn.");
            assertTrue(codeLeft - numberRight >= 10,
                    "The code text touches the gutter: gap=" + (codeLeft - numberRight));
        }
    }

    @Test
    void structuralEditsCannotBypassLengthOrCharacterRestrictions() {
        InputCode code = new InputCode("ab\ncd");
        code.setMaxLength(6);
        code.selectAll();
        code.onKeyPressed(Key.TAB, Modifiers.NONE, false);
        assertEquals("ab\ncd", code.text());
        code.setMaxLength(0);
        code.setAllowedCharacters(Input.CharacterKind.LETTERS);
        code.onKeyPressed(Key.SLASH, new Modifiers(false, true, false, false), false);
        assertEquals("ab\ncd", code.text());
        code.setAllowedCharacters(Input.CharacterKind.values());
        code.setText("    line");
        code.setCaretIndex(2);
        code.onKeyPressed(Key.ENTER, Modifiers.NONE, false);
        assertEquals("  \n    line", code.text());
    }

    @Test
    void tabIndentsSelectedLinesAndShiftTabOutdentsThem() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        try (WidgetManager manager = manager(new TestBackend())) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("one\ntwo");
            code.setBounds(CODE_BOUNDS);
            manager.add(code);
            manager.focus(code);

            code.setSelection(0, code.rawText().length());
            manager.handle(new KeyPressed(Key.TAB, Modifiers.NONE, false));
            assertEquals("    one\n    two", code.text());

            manager.handle(new KeyPressed(Key.TAB, new Modifiers(true, false, false, false),
                    false));
            assertEquals("one\ntwo", code.text());

            code.setCaretIndex(0);
            manager.handle(new KeyPressed(Key.TAB, Modifiers.NONE, false));
            assertEquals("    one\ntwo", code.text());
            assertEquals(4, code.caretIndex());

            code.setUseSpacesForTabs(false);
            code.setText("x");
            code.setCaretIndex(0);
            manager.handle(new KeyPressed(Key.TAB, Modifiers.NONE, false));
            assertEquals("\tx", code.text());
        }
    }

    @Test
    void autoIndentsNewLinesAndCanBeDisabled() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        try (WidgetManager manager = manager(new TestBackend())) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("    one\n  two");
            code.setBounds(CODE_BOUNDS);
            manager.add(code);
            manager.focus(code);
            code.setCaretIndex(code.rawText().length());

            manager.handle(new KeyPressed(Key.ENTER, Modifiers.NONE, false));

            assertEquals("    one\n  two\n  ", code.rawText());

            code.setAutoIndent(false);
            manager.handle(new KeyPressed(Key.ENTER, Modifiers.NONE, false));
            assertEquals("    one\n  two\n  \n", code.rawText());
        }
    }

    @Test
    void togglesLineCommentsWithCtrlSlash() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        try (WidgetManager manager = manager(new TestBackend())) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("one\n  two\n\nthree");
            code.setBounds(CODE_BOUNDS);
            manager.add(code);
            manager.focus(code);
            Modifiers command = new Modifiers(false, true, false, false);

            code.setSelection(0, code.rawText().length());
            manager.handle(new KeyPressed(Key.SLASH, command, false));
            assertEquals("// one\n  // two\n\n// three", code.rawText());

            code.setSelection(0, code.rawText().length());
            manager.handle(new KeyPressed(Key.SLASH, command, false));
            assertEquals("one\n  two\n\nthree", code.rawText());

            code.setLineComment("#");
            code.setSelection(0, code.rawText().length());
            manager.handle(new KeyPressed(Key.SLASH, command, false));
            assertEquals("# one\n  # two\n\n# three", code.rawText());
        }
    }

    @Test
    void selectsALineByPressingItsNumber() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        try (WidgetManager manager = manager(new TestBackend())) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("first\nsecond\nthird");
            code.setBounds(CODE_BOUNDS);
            manager.add(code);

            manager.handle(new PointerPressed(15, 15, MouseButton.LEFT, Modifiers.NONE));

            assertEquals("first",
                    code.rawText().substring(code.selectionStart(), code.selectionEnd()));
        }
    }

    @Test
    void drawsConfigurableGutterBracketAndGuideDecorations() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("class A {\n    int x = (1);\n}");
            Color marker = Color.hex("#010101");
            Color guide = Color.hex("#020202");
            Color bracket = Color.hex("#030303");
            code.setCurrentLineNumberBackgroundColor(marker);
            code.setIndentGuideColor(guide);
            code.setBracketHighlightColor(bracket);
            code.setBounds(CODE_BOUNDS);
            manager.add(code);
            manager.focus(code);
            code.setCaretIndex(code.rawText().indexOf(')'));

            manager.render();
            Set<Color> colors = roundedColors(backend);
            assertTrue(colors.contains(marker));
            assertTrue(colors.contains(guide));
            assertTrue(colors.contains(bracket));

            code.setHighlightCurrentLineNumber(false);
            code.setIndentGuides(false);
            code.setBracketHighlight(false);
            manager.render();
            colors = roundedColors(backend);
            assertFalse(colors.contains(marker));
            assertFalse(colors.contains(guide));
            assertFalse(colors.contains(bracket));
        }
    }

    @Test
    void showsTheCaretPositionInTheGutterOrFooter() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("one\ntwo");
            Color indicator = Color.hex("#040404");
            code.setLineColumnColor(indicator);
            code.setBounds(CODE_BOUNDS);
            manager.add(code);
            code.setCaretIndex(code.rawText().indexOf("two") + 1);

            code.setLineColumnPlacement(InputCode.LineColumnPlacement.BOTTOM);
            manager.render();
            assertTrue(textColors(backend).contains(indicator));

            code.setLineColumnPlacement(InputCode.LineColumnPlacement.GUTTER);
            manager.render();
            assertTrue(textColors(backend).contains(indicator));

            code.setLineColumnPlacement(InputCode.LineColumnPlacement.NONE);
            manager.render();
            assertFalse(textColors(backend).contains(indicator));
        }
    }

    @Test
    void reusesVisibleGlyphPositionsAcrossSyntaxChangesAndHorizontalScrolling() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            manager.setDefaultFont(manager.context().createFont(data.get(), 16));
            InputCode code = new InputCode("int a=1;".repeat(512) + "\t\uD83D\uDE00 return 42;");
            code.setShowLineNumbers(false);
            code.setBounds(CODE_BOUNDS);
            manager.add(code);
            manager.render();
            TextCommand highlighted = textCommands(backend).getFirst();
            assertTrue(code.horizontalScrollOffset() > 0);
            assertTrue(highlighted.glyphs().size() < 150);
            assertTrue(highlighted.colors().contains(
                    InputCode.SyntaxColors.defaults(manager.context().theme()).number()));
            code.setSyntaxHighlighting(false);
            manager.render();
            assertEquals(highlighted.glyphs(), textCommands(backend).getFirst().glyphs());
            code.setCaretIndex(0);
            manager.render();
            assertEquals(0, code.horizontalScrollOffset());
            assertTrue(textCommands(backend).getFirst().glyphs().size() < 150);
        }
    }

    @Test
    void drawsOnlyTheVisiblePartOfLargeDocuments() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            StringBuilder text = new StringBuilder();
            for (int index = 0; index < 1500; index++) {
                text.append("    int value = ").append(index).append(";\n");
            }
            InputCode code = new InputCode(text.toString());
            code.setBounds(CODE_BOUNDS);
            manager.add(code);

            manager.render();

            long textCommands = backend.lastDrawList().commands().stream()
                    .filter(TextCommand.class::isInstance).count();
            assertTrue(textCommands < 200, "Visible-line culling is missing: " + textCommands);
        }
    }

    @Test
    void customizesKeywordsAndSyntaxPalette() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("custom 7 \"x\" // note");
            InputCode.SyntaxColors palette = new InputCode.SyntaxColors(
                    Color.hex("#010203"), Color.hex("#040506"), Color.hex("#070809"),
                    Color.hex("#0A0B0C"), Color.hex("#0D0E0F"));
            code.setKeywords(Set.of("custom"));
            code.setSyntaxColors(palette);
            code.setShowLineNumbers(false);
            code.setBounds(CODE_BOUNDS);
            manager.add(code);

            manager.render();

            assertEquals(Set.of("custom"), code.keywords());
            Set<Color> colors = textColors(backend);
            assertTrue(colors.contains(palette.keyword()));
            assertTrue(colors.contains(palette.string()));
            assertTrue(colors.contains(palette.number()));
            assertTrue(colors.contains(palette.comment()));
        }
    }

    @Test
    void rehighlightsTheSameTextWhenKeywordsChange() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("alpha beta");
            code.setShowLineNumbers(false);
            code.setBounds(CODE_BOUNDS);
            manager.add(code);
            Color keyword = InputCode.SyntaxColors.defaults(manager.context().theme()).keyword();

            manager.render();
            assertFalse(textColors(backend).contains(keyword));

            code.setKeywords(Set.of("alpha"));
            manager.render();
            assertTrue(textColors(backend).contains(keyword));
        }
    }

    @Test
    void countsCaretColumnsInCodePoints() {
        String emoji = new String(Character.toChars(0x1F600));
        assertEquals("Ln 1, Col 3", InputCode.caretPositionLabel(emoji + "a", 3));
        assertEquals("Ln 2, Col 2", InputCode.caretPositionLabel("a\n" + emoji + "b", 4));
    }

    @Test
    void currentLineHighlightFollowsFocusAndDisablesWithTheEditor() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            InputCode code = new InputCode("one\ntwo");
            Color highlight = Color.hex("#112233");
            code.setCurrentLineColor(highlight);
            code.setBounds(CODE_BOUNDS);
            manager.add(code);
            manager.focus(code);

            manager.render();
            assertTrue(roundedColors(backend).contains(highlight));

            code.setEnabled(false);
            manager.render();
            assertFalse(roundedColors(backend).contains(highlight));
            assertTrue(textColors(backend).contains(
                    manager.context().theme().controlStyle().text(WidgetState.DISABLED)));
        }
    }

    private static List<TextCommand> textCommands(TestBackend backend) {
        List<TextCommand> commands = new ArrayList<>();
        for (var command : backend.lastDrawList().commands()) {
            if (command instanceof TextCommand text) {
                commands.add(text);
            }
        }
        return commands;
    }

    private static Set<Color> textColors(TestBackend backend) {
        return backend.lastDrawList().commands().stream()
                .filter(TextCommand.class::isInstance)
                .map(TextCommand.class::cast)
                .flatMap(command -> command.colors().stream())
                .collect(Collectors.toSet());
    }

    private static Set<Color> roundedColors(TestBackend backend) {
        return backend.lastDrawList().commands().stream()
                .filter(RoundedRectCommand.class::isInstance)
                .map(RoundedRectCommand.class::cast)
                .map(RoundedRectCommand::color)
                .collect(Collectors.toSet());
    }

    private static WidgetManager manager(TestBackend backend) {
        WidgetManager manager = new WidgetManager(new InputState(), backend);
        manager.resize(VIEWPORT);
        return manager;
    }
}
