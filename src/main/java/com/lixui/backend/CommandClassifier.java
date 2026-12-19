package com.lixui.backend;

import com.lixui.geometry.Rect;
import com.lixui.graphics.Color;
import com.lixui.render.DrawList;
import com.lixui.render.Texture;
import com.lixui.render.Viewport;
import com.lixui.render.command.BlurCommand;
import com.lixui.render.command.DrawCommand;
import com.lixui.render.command.ImageCommand;
import com.lixui.render.command.MaskBeginCommand;
import com.lixui.render.command.MaskEndCommand;
import com.lixui.render.command.MaskTextureBeginCommand;
import com.lixui.render.command.MaskTextureEndCommand;
import com.lixui.render.command.MeshCommand;
import com.lixui.render.command.RectContourCommand;
import com.lixui.render.command.RoundedRectCommand;
import com.lixui.render.command.TextCommand;

/**
 * Backend-independent inspection of draw commands used by both render backends.
 */
public final class CommandClassifier {
    private static final int VERTICES_PER_QUAD = 6;

    /**
     * Prevents instantiation of the utility class.
     *
     * @throws UnsupportedOperationException always
     */
    private CommandClassifier() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    /**
     * Finds an initial opaque fill that can be folded into a private layer's color clear.
     *
     * @param list ordered UI commands
     * @param viewport current target dimensions
     * @return clear color, or null when the first command must be drawn normally
     */
    public static Color background(DrawList list, Viewport viewport) {
        if (list.commands().isEmpty() || !(list.commands().getFirst() instanceof RoundedRectCommand fill)
                || fill.radius() != 0 || fill.color().a() != 1) {
            return null;
        }
        Rect bounds = fill.bounds();
        return bounds.x() == 0 && bounds.y() == 0 && bounds.width() == viewport.logicalWidth()
                && bounds.height() == viewport.logicalHeight() && bounds.equals(fill.clip()) ? fill.color() : null;
    }

    /**
     * Returns the stencil operation required by a command.
     *
     * @param command command to inspect
     * @return the stencil action
     */
    public static MaskAction maskAction(DrawCommand command) {
        if (command instanceof MaskBeginCommand || command instanceof MaskTextureBeginCommand) {
            return MaskAction.PUSH;
        }
        if (command instanceof MaskEndCommand || command instanceof MaskTextureEndCommand) {
            return MaskAction.POP;
        }
        return MaskAction.DRAW;
    }

    /**
     * Returns the texture sampled by a command, or the supplied fallback texture.
     *
     * @param command command to inspect
     * @param whiteTexture texture used by untextured commands
     * @return the sampled texture
     */
    public static Texture textureOf(DrawCommand command, Texture whiteTexture) {
        if (command instanceof BlurCommand blur && blur.texture() != null) {
            return blur.texture();
        }
        if (command instanceof ImageCommand image) {
            return image.texture();
        }
        if (command instanceof TextCommand text) {
            return text.texture();
        }
        if (command instanceof MaskTextureBeginCommand mask) {
            return mask.texture();
        }
        if (command instanceof MaskTextureEndCommand mask) {
            return mask.texture();
        }
        return whiteTexture;
    }

    /**
     * Returns the number of vertices emitted by a command.
     *
     * @param command command to inspect
     * @return the vertex count
     */
    public static int vertexCount(DrawCommand command) {
        if (command instanceof RectContourCommand contour && hollow(contour)) {
            return 4 * VERTICES_PER_QUAD;
        }
        if (command instanceof TextCommand text) {
            return Math.multiplyExact(text.glyphs().size(), VERTICES_PER_QUAD);
        }
        if (command instanceof MeshCommand mesh) {
            return mesh.vertices().size();
        }
        if (command instanceof MaskBeginCommand mask) {
            return mask.vertices().size();
        }
        if (command instanceof MaskEndCommand mask) {
            return mask.vertices().size();
        }
        return VERTICES_PER_QUAD;
    }

    static boolean hollow(RectContourCommand contour) {
        var transform = contour.transform();
        return contour.width() > 0 && transform.m00() == 1 && transform.m11() == 1
                && transform.m01() == 0 && transform.m10() == 0
                && Math.min(contour.bounds().width(), contour.bounds().height()) >= 96;
    }
}
