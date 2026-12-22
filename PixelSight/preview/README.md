# PixelSight 预览热更

改 UI 不用再出 APK、卸载重装。

原理：一个只装一次的「预览壳」APK（`com.pixelsight.shell`，不含任何界面代码），
启动时用 `DexClassLoader` 加载 `ui.dex`，反射实例化
`com.pixelsight.preview.PreviewEntry` 并调用 `UiPlugin.attach(activity)`。
壳每 1.2 秒问一次本地服务的 `/version`，变了就换新的 `ui.dex`，失败保留旧界面并 toast。

## 一次性准备（只做一次）

1. 启动推送服务（已经在跑的话跳过）：

   ```bash
   cd /root/projects/ui_gui/PixelSight
   node preview/server.mjs        # 监听 127.0.0.1:8011
   ```

2. 手机浏览器打开 <http://127.0.0.1:8011>，点「下载安装包」安装壳 APK。
3. 打开「PixelSight 预览」。如果没装过任何界面版本，它会显示等待预览服务；
   服务在跑的话一两秒内就会出现当前界面。

## 之后每次改 UI

1. 改 `app/src/main/java/com/pixelsight/**` 里的任意 UI 代码（`PreviewEntry`、`gui/*`、`hud/*`）。
2. 跑：

   ```bash
   bash preview/build-dex.sh     # javac + d8，约 8-10 秒
   ```

3. 手机上的预览壳 1-2 秒内自己换成新界面，不用碰手机。

构建失败或新 dex 运行时报错：壳会保留旧界面并 toast「加载失败：…」，把错误发我即可。

## 目录

| 路径 | 作用 |
|---|---|
| `preview/server.mjs` | 推送服务：`/` 安装页、`/shell.apk`、`/ui.dex`、`/version`、`/health` |
| `preview/build-dex.sh` | 编 `ui.dex` 并原子更新 `out/version` |
| `preview/build-shell.sh` | 一次性壳 APK 的构建（改了壳才需要重跑 + 重装） |
| `preview/shell/` | 壳的 AndroidManifest、`ShellActivity`、图标 |
| `app/src/main/java/com/pixelsight/preview/UiPlugin.java` | 壳 ↔ 界面 的契约接口 |
| `app/src/main/java/com/pixelsight/preview/PreviewEntry.java` | 全部界面装配代码（原来在 MainActivity 里） |
| `app/src/main/java/com/pixelsight/MainActivity.java` | 正式包入口：`attach(this)` 转发即可 |

## 约束与排查

- **别把资源（图片/XML 字体/布局/颜色资源）加进 UI**：壳里没有这些 res，
  图片放 `assets` 或代码绘制不受影响。当前代码本来就没有引用 `R.*`。
- **minSdk 26**：预览 dex 用 `--min-api 26` 编译（跳过 lambda 脱糖对 java 类库的依赖，构建更快）。
  正式包仍按 gradle 配置走。
- **`UiPlugin` 不能编进 `ui.dex`**：它必须由壳的父 ClassLoader 提供，
  `build-dex.sh` 已经把它从 d8 输入里剔除、只作为 `--classpath` 传入。
- 壳报「无法连接预览服务」：确认 `node preview/server.mjs` 在跑、浏览器能打开 `http://127.0.0.1:8011/health`。
  若 App 访问不了 127.0.0.1，可用 `BIND=0.0.0.0 node preview/server.mjs`，壳里已内置 `192.168.10.2:8011` 兜底。
- 手机端缓存位于 App 私有目录 `files/ui-*.dex`，只保留最近两个版本。
- 重启手机后需要重新启动 `node preview/server.mjs`（128MB 以内，很轻）。

## 工具链

`aapt2`、`javac`、`zipalign`、`apksigner`、`keytool` 用系统自带的；
`d8`(r8.jar) 和 Android 框架类来自 `/root/projects/111/build-libs/`
（可用 `ANDROID_JAR`、`R8_JAR` 环境变量覆盖）。
