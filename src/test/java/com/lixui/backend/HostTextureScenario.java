package com.lixui.backend;

import com.lixui.geometry.Rect;
import com.lixui.graphics.Color;
import com.lixui.render.Texture;
import com.lixui.widget.WidgetManager;
import com.lixui.widget.control.Button;
import com.lixui.widget.control.Image;

/** Shares one application texture between an image and a button icon. */
public final class HostTextureScenario {
    private HostTextureScenario() {
    }

    /**
     * Places both widgets inside the first 64 by 32 logical pixels.
     *
     * @param ui manager drawing through the wrapping layer
     * @param texture application texture visible to that layer
     */
    public static void attach(WidgetManager ui, Texture texture) {
        Image image = new Image(texture);
        image.setBounds(new Rect(0, 0, 32, 32));
        Button button = new Button();
        button.setBounds(new Rect(32, 0, 32, 32));
        button.setIcon(texture);
        button.setIconTint(Color.WHITE);
        ui.add(image).add(button);
    }
}
