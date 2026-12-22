package com.pixelsight;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.Window;

import com.pixelsight.preview.PreviewEntry;

/**
 * 正式包的入口。界面本身在 com.pixelsight.preview.PreviewEntry 里，
 * 这样预览壳（com.pixelsight.shell）能加载同一份代码，改 UI 不用重装。
 */
public class MainActivity extends Activity {

    private PreviewEntry ui;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);
        ui = new PreviewEntry();
        ui.attach(this);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (ui != null && ui.onKeyDown(this, keyCode, event)) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 9001) {
            boolean granted = resultCode == RESULT_OK && data != null;
            com.pixelsight.ai.AiPermissions.markScreenCaptureGranted(this, granted);
            if (granted) com.pixelsight.shell.AiCaptureService.start(this, resultCode, data);
            else com.pixelsight.shell.AiCaptureService.stop(this);
        }
    }
}
