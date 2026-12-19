package com.lixui.backend.opengl;

import com.lixui.backend.DrawBatch;
import com.lixui.backend.MaskAction;
import com.lixui.backend.ShaderPaint;
import com.lixui.geometry.Rect;
import com.lixui.graphics.Paint;
import com.lixui.render.DrawList;
import com.lixui.render.ImageData;
import com.lixui.render.RenderBackend;
import com.lixui.render.Texture;
import com.lixui.render.TextureFilter;
import com.lixui.render.TextureOptions;
import com.lixui.render.TextureWrap;
import com.lixui.render.Viewport;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL42;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * An OpenGL 3.3+ Core render backend for rounded rectangles and textured quads.
 * The backend batches consecutive commands that share a clip rectangle and texture, applies the clip
 * with a scissor test, and blends straight-alpha colors and textures with premultiplied output.
 * The caller must make the target framebuffer current before {@link #draw(DrawList)}.
 * Use {@link OpenGlLayer} to isolate UI attachments and preserve the host application's GL state.
 */
public final class OpenGlBackend implements RenderBackend {
    private static final int INITIAL_CAPACITY = 4096;

    private final List<DrawBatch<GlTexture>> batches = new ArrayList<>();
    private final Set<GlTexture> textures = new HashSet<>();
    private FloatBuffer vertices = MemoryUtil.memAllocFloat(INITIAL_CAPACITY);
    private GlTexture whiteTexture;
    private int program;
    private int blurProgram;
    private int blurViewport;
    private int blurEdges;
    private int vertexArray;
    private int instanceArray;
    private final boolean baseInstance = GL.getCapabilities().OpenGL42;
    private int vertexBuffer;
    private int vertexCapacity;
    private final long[] uploadFences = new long[3];
    private int uploadSlot;
    private int viewportLocation;
    private int hardEdgesLocation;
    private int textureLocation;
    private int paintLocation;
    private Viewport viewport;
    private int drawCallCount;

    /**
     * Creates the backend for the current OpenGL context.
     * The context must support OpenGL 3.3 Core or newer.
     *
     * @throws IllegalStateException if shader compilation or program linking fails
     */
    public OpenGlBackend() {
        try {
            program = createProgram();
            blurProgram = createProgram("rounded_rect.vert", "rounded_rect.frag", true);
            blurViewport = GL20.glGetUniformLocation(blurProgram, "uViewport");
            blurEdges = GL20.glGetUniformLocation(blurProgram, "uHardEdges");
            viewportLocation = GL20.glGetUniformLocation(program, "uViewport");
            hardEdgesLocation = GL20.glGetUniformLocation(program, "uHardEdges");
            textureLocation = GL20.glGetUniformLocation(program, "uTexture");
            paintLocation = GL20.glGetUniformLocation(program, "uPaint");
            createVertexArray();
            whiteTexture = (GlTexture) createTexture(new ImageData(1, 1, new byte[] {
                    (byte) 255, (byte) 255, (byte) 255, (byte) 255
            }));
        } catch (RuntimeException | Error exception) {
            close();
            throw exception;
        }
    }

    /**
     * Enables fragment-shader evaluation of shapes and gradients.
     *
     * @return true because analytic shapes are supported
     */
    @Override
    public boolean supportsAnalyticShapes() {
        return true;
    }

    /**
     * Reports distance field text support.
     *
     * @return true for the built-in shaders
     */
    @Override
    public boolean supportsMsdf() {
        return true;
    }

    /**
     * Enables analytic rectangle contours.
     *
     * @return true for fills and strokes with any number of gradient stops
     */
    @Override
    public boolean supportsRectContours() {
        return true;
    }

    /**
     * Enables per-fragment paint on triangle meshes.
     *
     * @return true for arbitrary gradient stop counts
     */
    @Override
    public boolean supportsGradientMeshes() {
        return true;
    }

    /**
     * Stores the logical and physical viewport for the next draw.
     *
     * @param viewport target viewport
     * @throws NullPointerException if {@code viewport} is null
     */
    @Override
    public void resize(Viewport viewport) {
        this.viewport = Objects.requireNonNull(viewport, "viewport");
    }

    /**
     * Creates a texture from RGBA8 image data with default sampling options in the current
     * OpenGL context.
     *
     * @param image image data with a top-left origin
     * @return the created texture
     * @throws NullPointerException if {@code image} is null
     */
    @Override
    public Texture createTexture(ImageData image) {
        return createTexture(image, TextureOptions.DEFAULT);
    }

    /**
     * Creates a texture from RGBA8 image data with explicit sampling options in the current
     * OpenGL context. Mipmaps are generated on the GPU when requested.
     *
     * @param image image data with a top-left origin
     * @param options filtering, wrapping and mipmap settings applied to the texture
     * @return the created texture
     * @throws NullPointerException if an argument is null
     */
    @Override
    public Texture createTexture(ImageData image, TextureOptions options) {
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(options, "options");
        try (OpenGlUploadState state = new OpenGlUploadState()) {
            return uploadTexture(image, options);
        }
    }

    private Texture uploadTexture(ImageData image, TextureOptions options) {
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        try {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, minFilter(options));
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, magFilter(options.filter()));
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrapMode(options.wrapU()));
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrapMode(options.wrapV()));

            ByteBuffer pixels = MemoryUtil.memAlloc(image.pixels().length);
            try {
                pixels.put(image.pixels()).flip();
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA8, image.width(), image.height(), 0,
                        GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            } finally {
                MemoryUtil.memFree(pixels);
            }
            if (options.mipmaps()) {
                GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
            }
        } catch (RuntimeException | Error exception) {
            GL11.glDeleteTextures(id);
            throw exception;
        }

        GlTexture texture = new GlTexture(this, id, image.width(), image.height(), true, options);
        textures.add(texture);
        return texture;
    }

    /**
     * Wraps an existing OpenGL texture owned by the host application.
     * The backend only samples the texture and never deletes it.
     * Texture coordinates use a top-left origin, so the host texture should be uploaded accordingly.
     *
     * @param textureId existing OpenGL texture name
     * @param width texture width in pixels
     * @param height texture height in pixels
     * @return a non-owning texture handle
     * @throws IllegalArgumentException if the texture name or a dimension is not positive
     */
    public Texture wrapTexture(int textureId, int width, int height) {
        return wrapTexture(textureId, width, height, TextureOptions.DEFAULT);
    }

    /**
     * Wraps an existing OpenGL texture owned by the host application and records the sampling
     * options associated with it. The backend never deletes the host texture.
     *
     * @param textureId existing OpenGL texture name
     * @param width texture width in pixels
     * @param height texture height in pixels
     * @param options sampling options that describe the host texture state
     * @return a non-owning texture handle
     * @throws NullPointerException if {@code options} is null
     * @throws IllegalArgumentException if the texture name or a dimension is not positive
     */
    public Texture wrapTexture(int textureId, int width, int height, TextureOptions options) {
        if (textureId <= 0) {
            throw new IllegalArgumentException("Texture name must be positive.");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Texture dimensions must be positive.");
        }
        Objects.requireNonNull(options, "options");
        return new GlTexture(this, textureId, width, height, false, options);
    }

    /**
     * Deletes a texture created by this backend. Wrapped host textures are ignored.
     * An owned texture from another backend is never deleted and is rejected.
     *
     * @param texture texture to release
     * @throws NullPointerException if {@code texture} is null
     * @throws IllegalArgumentException if the texture belongs to another backend
     */
    @Override
    public void destroyTexture(Texture texture) {
        GlTexture glTexture = asGlTexture(texture);
        if (!glTexture.owned()) {
            return;
        }
        if (glTexture.owner() != this) {
            throw new IllegalArgumentException("Texture belongs to another render backend.");
        }
        if (!textures.remove(glTexture)) {
            return;
        }
        GL11.glDeleteTextures(glTexture.id());
        if (whiteTexture == glTexture) {
            whiteTexture = null;
        }
    }

    /**
     * Draws all commands into the currently bound framebuffer.
     *
     * @param drawList commands to render
     * @throws NullPointerException if {@code drawList} is null
     * @throws IllegalArgumentException if a sampled texture has been released or belongs to another backend
     * @throws IllegalStateException if the viewport is unknown or masks lack an eight-bit stencil buffer
     */
    @Override
    public void draw(DrawList drawList) {
        draw(drawList, false);
    }

    void draw(DrawList drawList, boolean clearedBackground) {
        Objects.requireNonNull(drawList, "drawList");
        if (viewport == null) {
            throw new IllegalStateException("resize must be called before draw.");
        }

        drawCallCount = 0;
        var commands = drawList.commands();
        if (clearedBackground) {
            commands = commands.subList(1, commands.size());
        }
        int required = DrawBatch.requiredFloats(commands);
        if (required > vertices.capacity()) {
            int capacity = Math.max(required, Math.clamp(2L * vertices.capacity(), 0, Integer.MAX_VALUE));
            FloatBuffer grown = MemoryUtil.memAllocFloat(capacity);
            MemoryUtil.memFree(vertices);
            vertices = grown;
        }
        DrawBatch.collect(commands, viewport, whiteTexture, this::sampledTexture, vertices, batches, true);
        if (batches.isEmpty()) {
            return;
        }

        boolean usesStencil = usesStencil();
        if (usesStencil) {
            requireStencilBuffer();
        }
        GL11.glViewport(0, 0, viewport.framebufferWidth(), viewport.framebufferHeight());
        boolean scissorWasEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean stencilWasEnabled = GL11.glIsEnabled(GL11.GL_STENCIL_TEST);
        boolean multisampleWasEnabled = GL11.glIsEnabled(GL13.GL_MULTISAMPLE);
        int previousStencilMask = 0;
        int previousClearStencil = 0;
        if (usesStencil) {
            previousStencilMask = GL11.glGetInteger(GL11.GL_STENCIL_WRITEMASK);
            previousClearStencil = GL11.glGetInteger(GL11.GL_STENCIL_CLEAR_VALUE);
        }
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL13.glEnable(GL13.GL_MULTISAMPLE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        if (usesStencil) {
            GL11.glClearStencil(0);
            GL11.glStencilMask(0xFF);
            GL11.glClear(GL11.GL_STENCIL_BUFFER_BIT);
            GL11.glEnable(GL11.GL_STENCIL_TEST);
        } else {
            // Leave host stencil contents untouched when no mask needs them.
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glColorMask(true, true, true, true);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);

        GL30.glBindVertexArray(vertexArray);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
        vertices.flip();
        int baseVertex = uploadVertices();
        vertices.clear();

        GL20.glUseProgram(program);
        GL20.glUniform2f(viewportLocation, viewport.logicalWidth(), viewport.logicalHeight());
        GL20.glUniform1i(textureLocation, 0);
        GL20.glUniform1i(hardEdgesLocation, drawList.smoothEdges() ? 0 : 1);
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        Paint previousPaint = null;
        int previousStop = -1;
        Rect appliedClip = null;
        boolean clipVisible = false;
        int appliedStencilRef = Integer.MIN_VALUE;
        int appliedStencilMask = 0xFF;
        MaskAction appliedAction = null;
        int boundTexture = -1;
        boolean instanced = false;
        boolean blur = false;
        for (DrawBatch<GlTexture> batch : batches) {
            if (!Objects.equals(batch.clip(), appliedClip)) {
                appliedClip = batch.clip();
                clipVisible = applyClip(appliedClip);
            }
            if (!clipVisible) {
                continue;
            }
            if (usesStencil && (appliedStencilRef != batch.stencilRef()
                    || appliedStencilMask != batch.stencilMask()
                    || appliedAction != batch.action())) {
                if (appliedStencilMask != batch.stencilMask()) {
                    GL11.glStencilMask(batch.stencilMask());
                    appliedStencilMask = batch.stencilMask();
                }
                applyStencil(batch);
                appliedStencilRef = batch.stencilRef();
                appliedAction = batch.action();
            }
            if (blur != batch.blur()) {
                blur = batch.blur();
                GL20.glUseProgram(blur ? blurProgram : program);
                if (blur) {
                    GL20.glUniform2f(blurViewport, viewport.logicalWidth(), viewport.logicalHeight());
                    GL20.glUniform1i(blurEdges, drawList.smoothEdges() ? 0 : 1);
                }
            }
            if (!blur && (previousStop != batch.firstStop() || !Objects.equals(previousPaint, batch.paint()))) {
                applyPaint(batch.paint(), batch.firstStop());
                previousPaint = batch.paint();
                previousStop = batch.firstStop();
            }
            int textureId = batch.texture().id();
            if (textureId != boundTexture) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
                boundTexture = textureId;
            }
            if (instanced != batch.instanced()) {
                instanced = batch.instanced();
                GL30.glBindVertexArray(instanced ? instanceArray : vertexArray);
            }
            int first = baseVertex + batch.firstVertex();
            if (!instanced) {
                GL11.glDrawArrays(GL11.GL_TRIANGLES, first, batch.vertexCount());
            } else if (baseInstance) {
                GL42.glDrawArraysInstancedBaseInstance(GL11.GL_TRIANGLES, 0, 6, batch.vertexCount(), first);
            } else {
                configureAttributes((long) first * DrawBatch.FLOATS_PER_VERTEX * Float.BYTES);
                GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, batch.vertexCount());
            }
            drawCallCount++;
        }
        uploadFences[uploadSlot] = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        uploadSlot = (uploadSlot + 1) % uploadFences.length;

        GL11.glColorMask(true, true, true, true);
        if (usesStencil) {
            GL11.glStencilMask(previousStencilMask);
            GL11.glClearStencil(previousClearStencil);
        }
        if (stencilWasEnabled) {
            GL11.glEnable(GL11.GL_STENCIL_TEST);
        } else {
            GL11.glDisable(GL11.GL_STENCIL_TEST);
        }
        if (!scissorWasEnabled) {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }
        if (!multisampleWasEnabled) {
            GL11.glDisable(GL13.GL_MULTISAMPLE);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL20.glUseProgram(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL30.glBindVertexArray(0);
    }

    /**
     * Returns the number of draw calls issued by the most recent {@link #draw(DrawList)}.
     *
     * @return the draw call count of the last frame
     */
    @Override
    public int drawCallCount() {
        return drawCallCount;
    }

    /**
     * Deletes owned textures, the program, vertex array and vertex buffer.
     */
    @Override
    public void close() {
        batches.clear();
        for (GlTexture texture : textures) {
            if (texture.owned()) {
                GL11.glDeleteTextures(texture.id());
            }
        }
        textures.clear();
        whiteTexture = null;
        viewport = null;
        clearUploadFences();
        if (vertexBuffer != 0) {
            GL15.glDeleteBuffers(vertexBuffer);
            vertexBuffer = 0;
        }
        if (vertexArray != 0) {
            GL30.glDeleteVertexArrays(vertexArray);
            vertexArray = 0;
        }
        if (instanceArray != 0) {
            GL30.glDeleteVertexArrays(instanceArray);
            instanceArray = 0;
        }
        if (blurProgram != 0) {
            GL20.glDeleteProgram(blurProgram);
            blurProgram = 0;
        }
        if (program != 0) {
            GL20.glDeleteProgram(program);
            program = 0;
        }
        if (vertices != null) {
            MemoryUtil.memFree(vertices);
            vertices = null;
        }
    }

    private int uploadVertices() {
        int count = vertices.remaining() / DrawBatch.FLOATS_PER_VERTEX;
        long fence = uploadFences[uploadSlot];
        int status = fence == 0 ? GL32.GL_ALREADY_SIGNALED : GL32.glClientWaitSync(fence, 0, 0);
        if (count > vertexCapacity || status == GL32.GL_TIMEOUT_EXPIRED || status == GL32.GL_WAIT_FAILED) {
            // Orphan the store rather than stalling the host if the GPU is still using this slot.
            clearUploadFences();
            vertexCapacity = vertices.capacity() / DrawBatch.FLOATS_PER_VERTEX;
            long bytes = (long) vertexCapacity * DrawBatch.FLOATS_PER_VERTEX * Float.BYTES;
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, bytes * uploadFences.length, GL15.GL_STREAM_DRAW);
        } else if (fence != 0) {
            GL32.glDeleteSync(fence);
            uploadFences[uploadSlot] = 0;
        }
        int first = vertexCapacity * uploadSlot;
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, (long) first * DrawBatch.FLOATS_PER_VERTEX * Float.BYTES, vertices);
        return first;
    }

    private void clearUploadFences() {
        for (int i = 0; i < uploadFences.length; i++) {
            if (uploadFences[i] != 0) {
                GL32.glDeleteSync(uploadFences[i]);
                uploadFences[i] = 0;
            }
        }
    }

    private void createVertexArray() {
        vertexArray = GL30.glGenVertexArrays();
        vertexBuffer = GL15.glGenBuffers();
        GL30.glBindVertexArray(vertexArray);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
        configureAttributes(0);
        instanceArray = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(instanceArray);
        configureAttributes(0);
        for (int index = 0; index < 6; index++) {
            GL33.glVertexAttribDivisor(index, 1);
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL30.glBindVertexArray(0);
    }

    private static void configureAttributes(long offset) {
        int stride = DrawBatch.FLOATS_PER_VERTEX * Float.BYTES;
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, stride, offset);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, stride, offset + 2L * Float.BYTES);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 2, GL11.GL_FLOAT, false, stride, offset + 4L * Float.BYTES);
        GL20.glEnableVertexAttribArray(3);
        GL20.glVertexAttribPointer(3, 1, GL11.GL_FLOAT, false, stride, offset + 6L * Float.BYTES);
        GL20.glEnableVertexAttribArray(4);
        GL20.glVertexAttribPointer(4, 4, GL11.GL_FLOAT, false, stride, offset + 7L * Float.BYTES);
        GL20.glEnableVertexAttribArray(5);
        GL20.glVertexAttribPointer(5, 2, GL11.GL_FLOAT, false, stride, offset + 11L * Float.BYTES);
    }

    private static void requireStencilBuffer() {
        int target = GL30.GL_DRAW_FRAMEBUFFER;
        int attachment = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING) == 0
                ? GL11.GL_STENCIL : GL30.GL_STENCIL_ATTACHMENT;
        if (GL30.glGetFramebufferAttachmentParameteri(target, attachment,
                GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL11.GL_NONE
                || GL30.glGetFramebufferAttachmentParameteri(target, attachment,
                GL30.GL_FRAMEBUFFER_ATTACHMENT_STENCIL_SIZE) < 8) {
            throw new IllegalStateException("Masks require an eight-bit stencil buffer or OpenGlLayer.");
        }
    }

    private boolean usesStencil() {
        for (DrawBatch<GlTexture> batch : batches) {
            if (batch.action() != MaskAction.DRAW) {
                return true;
            }
        }
        return false;
    }

    private void applyStencil(DrawBatch<GlTexture> batch) {
        int compare = switch (batch.action()) {
            case RESTORE -> GL11.GL_LESS;
            case REPLACE -> GL11.GL_ALWAYS;
            default -> GL11.GL_EQUAL;
        };
        GL11.glStencilFunc(compare, batch.stencilRef(), batch.stencilMask());
        switch (batch.action()) {
            case DRAW -> {
                GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
                GL11.glColorMask(true, true, true, true);
            }
            case PUSH -> {
                GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_INCR);
                GL11.glColorMask(false, false, false, false);
            }
            case POP -> {
                GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_DECR);
                GL11.glColorMask(false, false, false, false);
            }
            case RESTORE, REPLACE -> {
                GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_REPLACE);
                GL11.glColorMask(false, false, false, false);
            }
            default -> throw new IllegalStateException("Unknown mask action.");
        }
    }

    private void applyPaint(Paint paint, int firstStop) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer parameters = stack.mallocFloat(ShaderPaint.FLOAT_COUNT);
            ShaderPaint.write(paint, firstStop, parameters);
            parameters.flip();
            GL20.glUniform4fv(paintLocation, parameters);
        }
    }

    private boolean applyClip(Rect clip) {
        float scaleX = viewport.scaleX();
        float scaleY = viewport.scaleY();
        float left = Math.max(clip.x() * scaleX, 0);
        float top = Math.max(clip.y() * scaleY, 0);
        float right = Math.min(clip.right() * scaleX, viewport.framebufferWidth());
        float bottom = Math.min(clip.bottom() * scaleY, viewport.framebufferHeight());
        if (right <= left || bottom <= top) {
            return false;
        }

        int scissorX = (int) Math.floor(left);
        int scissorY = (int) Math.floor(top);
        int scissorWidth = (int) Math.ceil(right) - scissorX;
        int scissorHeight = (int) Math.ceil(bottom) - scissorY;
        GL11.glScissor(scissorX,
                viewport.framebufferHeight() - scissorY - scissorHeight,
                scissorWidth,
                scissorHeight);
        return true;
    }

    private GlTexture sampledTexture(Texture texture) {
        GlTexture resolved = asGlTexture(texture);
        if (resolved.owned() && resolved != whiteTexture && !textures.contains(resolved)) {
            throw new IllegalArgumentException("Texture is released or belongs to a different render backend.");
        }
        return resolved;
    }

    private static GlTexture asGlTexture(Texture texture) {
        Objects.requireNonNull(texture, "texture");
        if (!(texture instanceof GlTexture glTexture)) {
            throw new IllegalArgumentException("Texture belongs to a different render backend.");
        }
        return glTexture;
    }

    private static int minFilter(TextureOptions options) {
        if (options.filter() == TextureFilter.NEAREST) {
            return options.mipmaps() ? GL11.GL_NEAREST_MIPMAP_NEAREST : GL11.GL_NEAREST;
        }
        return options.mipmaps() ? GL11.GL_LINEAR_MIPMAP_LINEAR : GL11.GL_LINEAR;
    }

    private static int magFilter(TextureFilter filter) {
        return filter == TextureFilter.NEAREST ? GL11.GL_NEAREST : GL11.GL_LINEAR;
    }

    private static int wrapMode(TextureWrap wrap) {
        return switch (wrap) {
            case CLAMP -> GL12.GL_CLAMP_TO_EDGE;
            case REPEAT -> GL11.GL_REPEAT;
            case MIRROR -> GL14.GL_MIRRORED_REPEAT;
        };
    }

    private static int createProgram() {
        return createProgram("rounded_rect.vert", "rounded_rect.frag");
    }

    static int createProgram(String vertexResource, String fragmentResource) {
        return createProgram(vertexResource, fragmentResource, false);
    }

    private static int createProgram(String vertexResource, String fragmentResource, boolean blur) {
        int vertexShader = createShader(GL20.GL_VERTEX_SHADER, loadShader(vertexResource));
        int fragmentShader;
        try {
            String source = loadShader(fragmentResource);
            if (blur) {
                source = source.replace("#version 330 core", "#version 330 core\n#define BLUR");
            }
            fragmentShader = createShader(GL20.GL_FRAGMENT_SHADER, source);
        } catch (RuntimeException | Error exception) {
            GL20.glDeleteShader(vertexShader);
            throw exception;
        }

        int linkedProgram = GL20.glCreateProgram();
        try {
            GL20.glAttachShader(linkedProgram, vertexShader);
            GL20.glAttachShader(linkedProgram, fragmentShader);
            GL20.glLinkProgram(linkedProgram);
            if (GL20.glGetProgrami(linkedProgram, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                throw new IllegalStateException("Failed to link OpenGL program: "
                        + GL20.glGetProgramInfoLog(linkedProgram));
            }
            return linkedProgram;
        } catch (RuntimeException | Error exception) {
            GL20.glDeleteProgram(linkedProgram);
            throw exception;
        } finally {
            GL20.glDeleteShader(vertexShader);
            GL20.glDeleteShader(fragmentShader);
        }
    }

    private static int createShader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("Failed to compile OpenGL shader: " + log);
        }
        return shader;
    }

    private static String loadShader(String name) {
        try (InputStream input = OpenGlBackend.class.getResourceAsStream(name)) {
            if (input == null) {
                throw new IllegalStateException("Missing shader resource: " + name);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to load shader resource: " + name, exception);
        }
    }

}
