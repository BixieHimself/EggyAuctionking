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
        // 界面实现在 PreviewEntry 里：先交给它处理（含 9001 授权后的框架自举与界面刷新）。
        // 以前这里自己实现 9001 且从不转发，导致 PreviewEntry.onActivityResult 整段不可达——
        // 授权回来后只有 onActivityResumed 的退避重检兜底，冷启动第一次授权常来不及拉起框架。
        if (ui != null && ui.onActivityResult(this, requestCode, resultCode, data)) return;
        if (requestCode == 9001) {
            boolean granted = resultCode == RESULT_OK && data != null;
            com.pixelsight.ai.AiPermissions.markScreenCaptureGranted(this, granted);
            if (granted) com.pixelsight.shell.AiCaptureService.start(this, resultCode, data);
            else com.pixelsight.shell.AiCaptureService.stop(this);
            try { com.pixelsight.ai.AiTools.ensureRuntime(this); } catch (Throwable ignored) {}
        }
    }
}
