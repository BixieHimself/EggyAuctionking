package com.pixelsight.preview;

import android.app.Activity;
import android.content.Intent;
import android.view.KeyEvent;

/**
 * 预览壳与界面代码之间的唯一契约。
 *
 * 这个接口必须同时存在于两处编译产物里，且二进制名完全一致：
 *  - 预览壳 APK（com.pixelsight.shell），由壳的 ClassLoader 提供
 *  - 热更 ui.dex（com.pixelsight.preview.PreviewEntry 实现它）
 *
 * 推送的 dex 只能看到壳（父 ClassLoader）里的类，反向不行，
 * 所以壳通过反射拿到实现类后，用本接口强转调用。
 */
public interface UiPlugin {

    /** 在 Activity 上装配全部界面。必须在主线程调用。 */
    void attach(Activity host);

    /** 返回 true 表示已消费该按键。 */
    boolean onKeyDown(Activity host, int keyCode, KeyEvent event);

    /** Activity onActivityResult 转发：返回 true 表示已消费（如 9001 录屏授权）。 */
    default boolean onActivityResult(Activity host, int requestCode, int resultCode, Intent data) {
        return false;
    }
}
