package com.lixui.demo;

import com.lixui.backend.opengl.OpenGlLayer;
import com.lixui.glfw.GlfwPlatform;
import com.lixui.input.InputState;
import com.lixui.render.Viewport;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * Displays the widget demo rendered with OpenGL 3.3 Core.
 *
 * <p>The demo requires an OpenGL 3.3 Core capable driver; forward-compatible contexts on newer
 * versions are accepted.</p>
 */
public final class OpenGlDemo {
    private OpenGlDemo() {
    }

    /**
     * Runs the OpenGL demo until its window is closed.
     * Accepts an optional {@code --placement=left|right} argument to occupy half of the monitor.
     * Use {@code --stress} to add the interactive stress panels.
     *
     * @param args command-line arguments
     * @throws IllegalStateException if the demo window cannot be initialized
     * @throws IllegalArgumentException if the placement argument is unknown
     */
    public static void main(String[] args) {
        DemoPlacement placement = DemoPlacement.fromArgs(args);
        InputState input = new InputState();
        try (DemoWindow window = new DemoWindow("LixUI Demo - OpenGL", GLFW.GLFW_OPENGL_API, placement);
                DemoInput inputAdapter = new DemoInput(window.handle(), input);
                GlfwPlatform platform = GlfwPlatform.install(window.handle())) {
            try {
                GLFW.glfwMakeContextCurrent(window.handle());
                GL.createCapabilities();
                GLFW.glfwSwapInterval(1);
                GL11.glClearColor(0.102f, 0.102f, 0.102f, 1.0f);
                try (OpenGlLayer backend = new OpenGlLayer();
                        DemoWidgetScene scene = new DemoWidgetScene(input, backend, platform)) {
                    if (Arrays.asList(args).contains("--stress")) {
                        scene.enableInteractiveStress();
                    }
                    if (Arrays.asList(args).contains("--rotation")) {
                        scene.showRotation();
                    } else if (!Arrays.asList(args).contains("--stress")) {
                        scene.showRendering();
                    }
                    window.show();
                    double previousTime = GLFW.glfwGetTime();

                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        IntBuffer width = stack.mallocInt(1);
                        IntBuffer height = stack.mallocInt(1);
                        IntBuffer logicalWidth = stack.mallocInt(1);
                        IntBuffer logicalHeight = stack.mallocInt(1);
                        while (!window.shouldClose()) {
                            GLFW.glfwPollEvents();
                            double currentTime = GLFW.glfwGetTime();
                            float deltaSeconds = (float) (currentTime - previousTime);
                            previousTime = currentTime;
                            window.framebufferSize(width, height);
                            window.windowSize(logicalWidth, logicalHeight);
                            int framebufferWidth = width.get(0);
                            int framebufferHeight = height.get(0);
                            int viewportWidth = logicalWidth.get(0);
                            int viewportHeight = logicalHeight.get(0);
                            if (framebufferWidth > 0 && framebufferHeight > 0
                                    && viewportWidth > 0 && viewportHeight > 0) {
                                scene.resize(new Viewport(framebufferWidth, framebufferHeight,
                                        viewportWidth, viewportHeight));
                                scene.update(deltaSeconds);
                                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                                scene.render();
                            }
                            GLFW.glfwSwapBuffers(window.handle());
                        }
                    }
                }
            } finally {
                GL.setCapabilities(null);
            }
        }
    }
}
