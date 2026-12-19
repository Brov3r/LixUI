<div align="center">
    <img alt="Header" width="100%" src="./assets/readme_header.svg" />
</div>

<p align="center">
    <a href="https://github.com/Brov3r/LixUI/actions/workflows/gradle.yml"><img alt="Build" src="https://img.shields.io/github/actions/workflow/status/Brov3r/LixUI/gradle.yml?branch=main&label=build"></a>
    <a href="https://github.com/Brov3r/LixUI/actions/workflows/codeql.yml"><img alt="CodeQL" src="https://img.shields.io/github/actions/workflow/status/Brov3r/LixUI/codeql.yml?branch=main&label=CodeQL"></a>
    <img alt="Java Version" src="https://img.shields.io/badge/Java-25-orange">
    <img alt="GitHub License" src="https://img.shields.io/github/license/Brov3r/LixUI?style=flat">
</p>

**LixUI** is a lightweight retained UI framework for LWJGL.

## 📸 Screenshots

| Dashboard · dark | Forms · light |
|:---:|:---:|
| ![](assets/showcase-dashboard.png) | ![](assets/showcase-forms.png) |

| Navigation · dark | Feedback · light |
|:---:|:---:|
| ![](assets/showcase-navigation.png) | ![](assets/showcase-feedback.png) |

Captured with `./gradlew demoShots`.

## ✨ Features

- Retained, backend-neutral widget tree with `HBox`, `VBox`, `Grid`, `Flow`, `Dock`, `Stack` and `Anchor` layouts.
- 70+ controls, including editable tables, virtual lists, trees, code editors, property grids and dockable tabs.
- OpenGL 3.3 and Vulkan: gradients, masks, blur, shadows, SVG icons and scalable text.
- Theming, animations, drag and drop, event propagation, property bindings and keyboard commands.
- Windowing-library agnostic: feed `InputState` and a `RenderBackend`; logging through SLF4J.

## 📦 Installation

Requires Java 25. Run `./gradlew buildReleaseJar` or download from
[Releases](https://github.com/Brov3r/LixUI/releases). Choose one JAR:

- `LixUI-<version>.jar` includes dependencies and Windows, Linux and macOS natives (x64 and ARM64).
- `LixUI-<version>-thin.jar` contains only LixUI. Supply SLF4J API, JSVG and LWJGL 3.4
  (core, GLFW, STB, HarfBuzz, msdfgen and your graphics backend), including matching platform natives.

For JitPack, set `<tag>` or the Maven property `lixui.tag` to the release tag.
For the thin JAR, append `:thin` in Gradle or use `<classifier>thin</classifier>` in Maven.

**Gradle (Groovy)**
```groovy
repositories { maven { url 'https://jitpack.io' } }
dependencies { implementation 'com.github.Brov3r:LixUI:<tag>' }
```

**Gradle (Kotlin DSL)**
```kotlin
repositories { maven("https://jitpack.io") }
dependencies { implementation("com.github.Brov3r:LixUI:<tag>") }
```

**Maven**
```xml
<repository>
  <id>jitpack.io</id>
  <url>https://jitpack.io</url>
</repository>

<dependency>
  <groupId>com.github.Brov3r</groupId>
  <artifactId>LixUI</artifactId>
  <version>${lixui.tag}</version>
</dependency>
```

## 🚀 Quick Start

```java
InputState input = new InputState();
WidgetManager ui = new WidgetManager(input, backend); // OpenGlBackend, VulkanLayer, ...
ui.resize(new Viewport(fbWidth, fbHeight, windowWidth, windowHeight));
ui.setDefaultFont(ui.context().createFont(FontData.from(path), 16));

Button hello = new Button("Hello");
hello.setOnAction(() -> hello.setText("Clicked"));
ui.add(hello);

// Each frame:
ui.update(deltaSeconds);
ui.render();
```

`createFont` loads Unicode pages on demand (8 MiB extra per face) and uses HarfBuzz for complex scripts.
Use `createShapedFont` for full shaping or `createFixedFont` for fixed coverage.
Widgets rescale SVGs and use MSDF for enlarged text from 36 physical pixels. Disable MSDF with
`ui.renderer().setMsdfEnabled(false)` or all scale variants with `setScaleAwareRasterization(false)`.

### Embedding into an existing app

```java
InputState input = new InputState();
try (GlfwPlatform platform = GlfwPlatform.install(window);
     WidgetManager ui = new WidgetManager(input, backend, platform);
     GlfwInput adapter = GlfwInput.installFiltered(window, ui::processInput)) {
    while (!GLFW.glfwWindowShouldClose(window)) {
        // ... the host's own update and scene rendering ...
        ui.resize(new Viewport(fbWidth, fbHeight, winWidth, winHeight)); // when it changes
        ui.update(deltaSeconds);
        ui.render();                    // draw UI over the host scene
        GLFW.glfwSwapBuffers(window);
    }
}
```

Install the adapter after the host callbacks to forward unconsumed events.
`layer.backend().wrapTexture(...)` samples an existing texture; the host retains ownership and handles synchronization.
With Vulkan, record the UI between
`VulkanLayer.beginFrame(cmd)`/`endFrame()` and call `composite(cmd)` inside the host render pass.

## 🧪 Running the Demos

Both demos open **Basics → Rendering**. Use **Rotate X / Y / Z** or pass `--args=--rotation`.

```shell
./gradlew demoOpenGl
./gradlew demoVulkan
./gradlew demoBoth
./gradlew demoStress --args="--pipeline --frames=480"
```

`demoBoth` opens both backends side by side. Vulkan requires a compatible driver and loader.

## ⚖️ License

This project is licensed under the [MIT License](./LICENSE).
