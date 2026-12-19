package com.lixui.widget.control;

import com.lixui.geometry.Point;
import com.lixui.geometry.Rect;
import com.lixui.graphics.Color;
import com.lixui.input.InputState;
import com.lixui.input.Key;
import com.lixui.input.Modifiers;
import com.lixui.input.MouseButton;
import com.lixui.input.event.CharTyped;
import com.lixui.input.event.FocusChanged;
import com.lixui.input.event.KeyPressed;
import com.lixui.input.event.PointerMoved;
import com.lixui.input.event.PointerPressed;
import com.lixui.input.event.PointerReleased;
import com.lixui.platform.Cursor;
import com.lixui.platform.UiPlatform;
import com.lixui.render.Viewport;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.MeshCommand;
import com.lixui.render.command.RoundedRectCommand;
import com.lixui.render.command.TextCommand;
import com.lixui.text.Font;
import com.lixui.text.FontData;
import com.lixui.text.Glyph;
import com.lixui.text.SystemFonts;
import com.lixui.theme.Theme;
import com.lixui.theme.WidgetState;
import com.lixui.theme.WidgetStyle;
import com.lixui.widget.Panel;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.testsupport.TestBackend;
import com.lixui.widget.testsupport.TestViewports;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputTest {
    private static final Viewport VIEWPORT = TestViewports.LOGICAL;
    private static final Rect FIELD_BOUNDS = new Rect(0, 0, 240, 30);
    private static final Modifiers CTRL = new Modifiers(false, true, false, false);
    private static final Modifiers SHIFT = new Modifiers(true, false, false, false);
    private static final Modifiers CTRL_SHIFT = new Modifiers(true, true, false, false);

    @Test
    void keepsCaretOutsideAClusterFormedByInsertion() {
        Input input = new Input("👩💻");
        input.setCaretIndex(2);
        input.insertText("\u200D", false);
        assertEquals("👩‍💻", input.rawText());
        assertEquals(5, input.caretIndex());
        assertFalse(input.hasSelection());
        input.onKeyPressed(Key.BACKSPACE, Modifiers.NONE, false);
        assertEquals("", input.rawText());
    }

    @Test
    void previewsImeTextWithoutPublishingItAndCommitsAsOneUndoStep() {
        InputState queue = new InputState();
        try (WidgetManager manager = new WidgetManager(queue, new TestBackend())) {
            for (Input field : List.of(new Input(), new InputArea(), new InputCode())) {
                manager.add(field);
                manager.focus(field);
                field.setText("abc");
                field.setSelection(1, 2);
                int[] changes = {0};
                field.setOnChange(value -> changes[0]++);
                queue.textComposition("", "かな", 1);
                queue.keyPressed(Key.ENTER, Modifiers.NONE, false);
                manager.update(0);
                assertEquals("aかなc", field.displayText());
                assertEquals(2, field.displayCaret());
                assertEquals("abc", field.rawText());
                assertEquals(0, changes[0]);
                queue.textComposition("仮名", "", 0);
                manager.update(0);
                assertEquals("a仮名c", field.rawText());
                assertEquals(1, changes[0]);
                queue.keyPressed(Key.Z, CTRL, false);
                manager.update(0);
                assertEquals("abc", field.rawText());
                assertEquals(1, field.selectionStart());
                assertEquals(2, field.selectionEnd());
            }
        }
    }

    @Test
    void hidesSecretCompositionAndCancelsItOnWindowBlur() {
        InputState queue = new InputState();
        try (WidgetManager manager = new WidgetManager(queue, new TestBackend())) {
            Input field = new Input("a");
            field.setSecret(true);
            manager.add(field);
            manager.focus(field);
            queue.textComposition("", "😀a", 2);
            manager.update(0);
            assertEquals("***", field.displayText());
            assertEquals(2, field.displayCaret());
            queue.focusChanged(false);
            queue.textComposition("x", "", 0);
            queue.focusChanged(true);
            manager.update(0);
            assertEquals("*", field.displayText());
            assertEquals("a", field.rawText());
            assertThrows(IllegalArgumentException.class, () -> queue.textComposition("", "😀", 1));
        }
    }

    @Test
    void typesAndDeletesWholeCodePoints() {
        try (WidgetManager manager = manager(new TestBackend(), new ClipboardPlatform())) {
            Input input = new Input();
            input.setBounds(FIELD_BOUNDS);
            manager.add(input);
            manager.focus(input);
            input.setText("A");

            manager.handle(new CharTyped(0x1F600));
            manager.handle(new CharTyped('B'));

            assertEquals("A\uD83D\uDE00B", input.text());
            assertEquals(4, input.caretIndex());

            manager.handle(new KeyPressed(Key.BACKSPACE, Modifiers.NONE, false));
            assertEquals("A\uD83D\uDE00", input.text());

            manager.handle(new KeyPressed(Key.BACKSPACE, Modifiers.NONE, false));
            assertEquals("A", input.text());
            assertEquals(1, input.caretIndex());

            input.setText("e\u0301x");
            manager.handle(new KeyPressed(Key.BACKSPACE, Modifiers.NONE, false));
            manager.handle(new KeyPressed(Key.BACKSPACE, Modifiers.NONE, false));
            assertEquals("", input.text());
        }
    }

    @Test
    void dropsUnpairedSurrogates() {
        String broken = "a" + (char) 0xD800 + "b" + (char) 0xDC00 + "c";
        Input input = new Input(broken);
        assertEquals("abc", input.text());

        input.setText("x" + (char) 0xDC00 + "y");
        assertEquals("xy", input.text());

        InputArea area = new InputArea();
        assertTrue(area.insertText("p" + (char) 0xD800 + "q", false));
        assertEquals("pq", area.text());
    }

    @Test
    void editsWithSelectionShortcutsAndHistory() {
        ClipboardPlatform platform = new ClipboardPlatform();
        try (WidgetManager manager = manager(new TestBackend(), platform)) {
            Input input = new Input("abc def");
            input.setBounds(FIELD_BOUNDS);
            manager.add(input);
            manager.focus(input);

            manager.handle(new KeyPressed(Key.END, Modifiers.NONE, false));
            manager.handle(new KeyPressed(Key.LEFT, CTRL_SHIFT, false));
            assertEquals(4, input.selectionStart());
            assertEquals(7, input.selectionEnd());

            manager.handle(new CharTyped('X'));
            assertEquals("abc X", input.text());

            manager.handle(new KeyPressed(Key.Z, CTRL, false));
            assertEquals("abc def", input.text());
            assertEquals(4, input.selectionStart());
            assertEquals(7, input.selectionEnd());

            manager.handle(new KeyPressed(Key.Y, CTRL, false));
            assertEquals("abc X", input.text());

            manager.handle(new KeyPressed(Key.A, CTRL, false));
            manager.handle(new KeyPressed(Key.C, CTRL, false));
            assertEquals("abc X", platform.clipboardText);

            manager.handle(new KeyPressed(Key.X, CTRL, false));
            assertEquals("", input.text());
            assertEquals("abc X", platform.clipboardText);

            manager.handle(new KeyPressed(Key.V, CTRL, false));
            assertEquals("abc X", input.text());
        }
    }

    @Test
    void limitsLengthAndRejectsControlText() {
        Input input = new Input("abc\ndef\tghi");
        assertEquals("abc def ghi", input.text());

        input.setMaxLength(5);
        assertEquals("abc d", input.text());

        try (WidgetManager manager = manager(new TestBackend(), new ClipboardPlatform())) {
            input.setBounds(FIELD_BOUNDS);
            manager.add(input);
            manager.focus(input);

            manager.handle(new CharTyped('Z'));
            assertEquals("abc d", input.text());

            input.setSelection(0, 1);
            manager.handle(new CharTyped('X'));
            assertEquals("Xbc d", input.text());
            assertFalse(input.onCharTyped('\n'));

            input.setReadOnly(true);
            manager.handle(new CharTyped('Y'));
            manager.handle(new KeyPressed(Key.BACKSPACE, Modifiers.NONE, false));
            assertEquals("Xbc d", input.text());
        }
    }

    @Test
    void pointerDragSelectsTextAndDoubleClickSelectsWord() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend, new ClipboardPlatform())) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            Input input = new Input("alpha beta");
            input.setBounds(FIELD_BOUNDS);
            manager.add(input);
            manager.render();

            float padding = manager.context().theme().controlStyle().padding();
            float alphaWidth = font.measure("alpha ").width();
            manager.handle(new PointerPressed(padding + 1, 15, MouseButton.LEFT,
                    Modifiers.NONE));
            manager.handle(new PointerMoved(padding + alphaWidth - 1, 15));
            manager.handle(new PointerReleased(padding + alphaWidth - 1, 15, MouseButton.LEFT,
                    Modifiers.NONE));

            assertTrue(input.hasSelection());
            assertEquals(0, input.selectionStart());
            assertTrue(input.selectionEnd() >= 5);

            float betaX = padding + alphaWidth + font.measure("be").width() / 2;
            click(manager, betaX, 15);
            manager.update(0.01f);
            click(manager, betaX, 15);

            assertEquals("beta", input.text().substring(input.selectionStart(),
                    input.selectionEnd()));

            manager.update(0.01f);
            click(manager, betaX, 15);
            assertEquals(0, input.selectionStart());
            assertEquals(input.text().length(), input.selectionEnd());
        }
    }

    @Test
    void focusLossStopsAnUnfinishedSelectionDrag() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        try (WidgetManager manager = manager(new TestBackend(), new ClipboardPlatform())) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            Input input = new Input("alpha beta");
            input.setBounds(FIELD_BOUNDS);
            manager.add(input);
            manager.render();

            float padding = manager.context().theme().controlStyle().padding();
            float alphaWidth = font.measure("alpha ").width();
            manager.handle(new PointerPressed(padding + 1, 15, MouseButton.LEFT,
                    Modifiers.NONE));
            manager.handle(new PointerMoved(padding + alphaWidth - 1, 15));
            assertTrue(input.hasSelection());
            manager.handle(new FocusChanged(false));
            manager.handle(new FocusChanged(true));
            int start = input.selectionStart();
            int end = input.selectionEnd();

            manager.handle(new PointerMoved(padding + font.measure("alpha beta").width() - 1, 15));

            assertEquals(start, input.selectionStart());
            assertEquals(end, input.selectionEnd());
        }
    }

    @Test
    void keepsControlSurfaceAndAbsoluteTextClipInsideAnInheritedStyle() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend, new ClipboardPlatform())) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            Theme theme = manager.context().theme();
            Color red = Color.hex("#FF0000");
            WidgetStyle inherited = new WidgetStyle(red, red, red, red,
                    theme.text(), theme.textMuted(), theme.border(), theme.focusRing(), 0, 0, 0);
            Panel root = new Panel();
            root.setStyle(inherited);
            root.setBounds(new Rect(0, 0, 500, 200));
            Input input = new Input("Hi");
            input.setBounds(new Rect(40, 80, 200, 36));
            root.add(input);
            manager.add(root);
            manager.render();

            List<DrawCommand> commands = backend.lastDrawList().commands();
            boolean controlSurface = commands.stream()
                    .filter(RoundedRectCommand.class::isInstance)
                    .map(RoundedRectCommand.class::cast)
                    .anyMatch(command -> command.color().equals(
                            theme.controlStyle().background(WidgetState.NORMAL)));
            assertTrue(controlSurface);

            TextCommand text = commands.stream()
                    .filter(TextCommand.class::isInstance)
                    .map(TextCommand.class::cast)
                    .findFirst()
                    .orElseThrow();
            Point center = text.transform().apply(text.glyphs().getFirst().bounds().center());
            assertTrue(text.clip().contains(center.x(), center.y()));
        }
    }

    @Test
    void maskedValuesKeepLiteralLikeDataAcrossConfigurationChanges() {
        Input input = new Input();
        input.setMask("7xx");
        input.onCharTyped('7');
        input.onCharTyped('2');
        input.setMaxLength(2);
        input.setAllowedCharacters(Input.CharacterKind.DIGITS);
        input.setMask("7xx");
        assertEquals("72", input.rawText());
        assertEquals("772", input.text());
    }

    @Test
    void supplementaryMaskLiteralsUseBothUtf16Units() {
        Input input = new Input();
        String icon = "\uD83D\uDE00";
        input.setMask("x" + icon + "x");
        input.setText("A" + icon + "B");
        assertEquals("AB", input.rawText());
        assertEquals(3, input.displayIndexForRaw(1));
        assertEquals(1, input.rawIndexForDisplay(2));
        input.setSelection(1, 2);
        input.insertText(icon + "C", true);
        assertEquals("AC", input.rawText());
    }

    @Test
    void historyCannotRestoreTextRejectedByNewLimits() {
        Input input = new Input("1234");
        input.onKeyPressed(Key.BACKSPACE, Modifiers.NONE, false);
        input.setMaxLength(3);
        input.onKeyPressed(Key.Z, CTRL, false);
        assertEquals("123", input.rawText());
        input.setText("1");
        input.onCharTyped('a');
        input.onKeyPressed(Key.Z, CTRL, false);
        input.setAllowedCharacters(Input.CharacterKind.DIGITS);
        input.onKeyPressed(Key.Y, CTRL, false);
        assertEquals("1", input.rawText());
    }

    @Test
    void replacingASelectionWithItselfDoesNotFireAChange() {
        Input input = new Input("e\u0301x");
        assertEquals(2, input.caretForDisplay(1));
        int[] changes = {0};
        input.setOnChange(value -> changes[0]++);
        input.selectAll();
        input.insertText(input.rawText(), true);
        assertFalse(input.hasSelection());
        assertEquals(0, changes[0]);
    }

    @Test
    void pastesIntoTheRemainingTokensOfAMixedMask() {
        ClipboardPlatform platform = new ClipboardPlatform();
        try (WidgetManager manager = manager(new TestBackend(), platform)) {
            Input field = new Input();
            field.setMask("aa-99");
            field.setBounds(FIELD_BOUNDS);
            manager.add(field);
            manager.focus(field);
            field.setText("AB");
            field.setCaretIndex(2);
            platform.clipboardText = "12";
            manager.handle(new KeyPressed(Key.V, CTRL, false));
            assertEquals("AB-12", field.text());
            field.setSelection(1, 4);
            platform.clipboardText = "C-34";
            manager.handle(new KeyPressed(Key.V, CTRL, false));
            assertEquals("AC-34", field.text());
        }
    }

    @Test
    void formatsCustomMasksAndFiltersMaskTokens() {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend, new ClipboardPlatform())) {
            Input phone = new Input();
            phone.setMask("+7 (xxx) xxx-xx-xx");
            phone.setBounds(FIELD_BOUNDS);
            manager.add(phone);
            manager.focus(phone);

            for (char digit : "1234567890".toCharArray()) {
                manager.handle(new CharTyped(digit));
            }

            assertEquals("+7 (123) 456-78-90", phone.text());
            assertEquals("1234567890", phone.rawText());

            manager.handle(new KeyPressed(Key.BACKSPACE, Modifiers.NONE, false));
            assertEquals("+7 (123) 456-78-9", phone.text());
            assertEquals("123456789", phone.rawText());

            Input date = new Input();
            date.setMask("99.99.9999");
            date.setText("12.34.2025");
            assertEquals("12.34.2025", date.text());
            assertEquals("12342025", date.rawText());

            date.setBounds(FIELD_BOUNDS);
            manager.add(date);
            manager.focus(date);
            date.setSelection(0, date.rawText().length());
            manager.handle(new CharTyped('a'));

            assertEquals("12.34.2025", date.text());
        }
    }

    @Test
    void keepsFilledMaskContentWhenInsertingWithoutFreeSlots() {
        try (WidgetManager manager = manager(new TestBackend(), new ClipboardPlatform())) {
            Input date = new Input();
            date.setMask("99.99.9999");
            date.setText("31.12.2025");
            date.setBounds(FIELD_BOUNDS);
            manager.add(date);
            manager.focus(date);

            date.setCaretIndex(0);
            manager.handle(new CharTyped('9'));
            assertEquals("31.12.2025", date.text());
            assertEquals("31122025", date.rawText());

            date.setCaretIndex(2);
            manager.handle(new CharTyped('9'));
            assertEquals("31.12.2025", date.text());
            assertEquals("31122025", date.rawText());
            assertEquals(2, date.caretIndex());
        }
    }

    @Test
    void limitsMaskInsertionToFreeSlotsWithoutDroppingTheTail() {
        ClipboardPlatform platform = new ClipboardPlatform();
        platform.clipboardText = "999";
        try (WidgetManager manager = manager(new TestBackend(), platform)) {
            Input date = new Input();
            date.setMask("99.99.9999");
            date.setText("31.12.20");
            date.setBounds(FIELD_BOUNDS);
            manager.add(date);
            manager.focus(date);

            date.setCaretIndex(0);
            manager.handle(new KeyPressed(Key.V, CTRL, false));

            assertEquals("99.31.1220", date.text());
            assertEquals("99311220", date.rawText());
            assertEquals(2, date.caretIndex());
        }
    }

    @Test
    void restrictsAcceptedCharacterKinds() {
        Input input = new Input("abc123!@#");
        input.setAllowedCharacters(Input.CharacterKind.DIGITS);
        assertEquals("123", input.text());
        assertEquals(Set.of(Input.CharacterKind.DIGITS), input.allowedCharacters());

        try (WidgetManager manager = manager(new TestBackend(), new ClipboardPlatform())) {
            input.setBounds(FIELD_BOUNDS);
            manager.add(input);
            manager.focus(input);

            manager.handle(new CharTyped('4'));
            assertEquals("1234", input.text());
            manager.handle(new CharTyped('x'));
            assertEquals("1234", input.text());

            input.setAllowedCharacters(Input.CharacterKind.DIGITS, Input.CharacterKind.LETTERS);
            manager.handle(new CharTyped('x'));
            assertEquals("1234x", input.text());

            input.setAllowedCharacters(Input.CharacterKind.SYMBOLS);
            assertEquals("", input.text());
            manager.handle(new CharTyped('!'));
            assertEquals("!", input.text());
        }
        assertThrows(NullPointerException.class,
                () -> input.setAllowedCharacters((Input.CharacterKind[]) null));
    }

    @Test
    void hidesSecretCharactersAndBlocksClipboardCopy() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        ClipboardPlatform platform = new ClipboardPlatform();
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend, platform)) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            Input input = new Input("Pass");
            input.setBounds(FIELD_BOUNDS);
            input.setSecret(true);
            manager.add(input);
            manager.focus(input);
            manager.render();

            TextCommand text = backend.lastDrawList().commands().stream()
                    .filter(TextCommand.class::isInstance)
                    .map(TextCommand.class::cast)
                    .findFirst()
                    .orElseThrow();
            Glyph mask = font.glyph(input.secretCharacter());
            assertTrue(mask != null);
            assertEquals(mask.width(), text.glyphs().getFirst().bounds().width(), 0.01f);

            input.selectAll();
            manager.handle(new KeyPressed(Key.C, CTRL, false));
            assertEquals("", platform.clipboardText);
            assertEquals("Pass", input.text());

            input.setSecret(false);
            manager.handle(new KeyPressed(Key.C, CTRL, false));
            assertEquals("Pass", platform.clipboardText);
        }
    }

    @Test
    void drawsAnalyticRoundedSurfaceWithoutTessellatedBorder() {
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend, new ClipboardPlatform())) {
            Input input = new Input("Hi");
            input.setBounds(FIELD_BOUNDS);
            manager.add(input);
            manager.render();

            List<DrawCommand> commands = backend.lastDrawList().commands();
            assertTrue(commands.stream().noneMatch(MeshCommand.class::isInstance));
            long rounded = commands.stream().filter(RoundedRectCommand.class::isInstance).count();
            assertEquals(2, rounded);
        }
    }

    @Test
    void disabledFieldRejectsEditsAndHidesCaretAndSelection() {
        Optional<FontData> data = SystemFonts.findDefault();
        Assumptions.assumeTrue(data.isPresent(), "No readable system font is installed.");
        TestBackend backend = new TestBackend();
        try (WidgetManager manager = manager(backend, new ClipboardPlatform())) {
            Font font = manager.context().createFont(data.get(), 16);
            manager.setDefaultFont(font);
            Input input = new Input("Hi");
            input.setBounds(FIELD_BOUNDS);
            manager.add(input);
            manager.focus(input);
            input.selectAll();

            input.setEnabled(false);

            assertFalse(input.isFocused());
            assertTrue(input.insertText("X", false));
            assertEquals("Hi", input.text());

            manager.render();
            List<DrawCommand> commands = backend.lastDrawList().commands();
            assertEquals(2, commands.stream()
                    .filter(RoundedRectCommand.class::isInstance).count());
            TextCommand text = commands.stream()
                    .filter(TextCommand.class::isInstance)
                    .map(TextCommand.class::cast)
                    .findFirst()
                    .orElseThrow();
            assertEquals(manager.context().theme().controlStyle().text(WidgetState.DISABLED),
                    text.colors().getFirst());
        }
    }

    @Test
    void validatesConfigurationAndNormalizesPlaceholder() {
        Input input = new Input();
        assertThrows(NullPointerException.class, () -> new Input(null));
        assertThrows(NullPointerException.class, () -> input.setText(null));
        assertThrows(NullPointerException.class, () -> input.setPlaceholder(null));
        assertThrows(IllegalArgumentException.class, () -> input.setMaxLength(-1));

        input.setPlaceholder("type\nhere");
        assertEquals("type here", input.placeholder());
        input.setText("a\nb");
        assertEquals("a b", input.text());
        input.setMaxLength(0);
        input.setReadOnly(true);
        assertTrue(input.isReadOnly());
    }

    private static void click(WidgetManager manager, float x, float y) {
        manager.handle(new PointerPressed(x, y, MouseButton.LEFT, Modifiers.NONE));
        manager.handle(new PointerReleased(x, y, MouseButton.LEFT, Modifiers.NONE));
    }

    private static WidgetManager manager(TestBackend backend, UiPlatform platform) {
        WidgetManager manager = new WidgetManager(new InputState(), backend, platform);
        manager.resize(VIEWPORT);
        return manager;
    }

    private static final class ClipboardPlatform implements UiPlatform {
        private String clipboardText = "";

        /**
         * Reads the in-memory clipboard.
         *
         * @return most recently stored text
         */
        @Override
        public String clipboardText() {
            return clipboardText;
        }

        /**
         * Replaces the in-memory clipboard contents.
         *
         * @param text content available to subsequent paste operations
         */
        @Override
        public void setClipboardText(String text) {
            clipboardText = text;
        }

        /**
         * Ignores cursor changes while editing text.
         *
         * @param cursor requested pointer shape
         */
        @Override
        public void setCursor(Cursor cursor) {
        }
    }
}
