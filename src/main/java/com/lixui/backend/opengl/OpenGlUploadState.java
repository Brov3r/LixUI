package com.lixui.backend.opengl;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;

/** Limits texture uploads to unit zero and tightly packed client memory. */
final class OpenGlUploadState implements AutoCloseable {
    private static final int[] PARAMETERS = {
            GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH,
            GL11.GL_UNPACK_SKIP_PIXELS, GL11.GL_UNPACK_SKIP_ROWS
    };
    private final int[] unpack = new int[PARAMETERS.length];
    private final int buffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
    private final int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
    private final int texture;

    OpenGlUploadState() {
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
        for (int i = 0; i < PARAMETERS.length; i++) {
            unpack[i] = GL11.glGetInteger(PARAMETERS[i]);
            GL11.glPixelStorei(PARAMETERS[i], i == 0 ? 1 : 0);
        }
    }

    /** Restores the host's unpack state, unit-zero texture and active texture unit. */
    @Override
    public void close() {
        GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
        for (int i = 0; i < PARAMETERS.length; i++) {
            GL11.glPixelStorei(PARAMETERS[i], unpack[i]);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL13.glActiveTexture(active);
    }
}
