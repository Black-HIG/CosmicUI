# Cosmic UI

用星图浏览设置。星系代表分类，恒星代表模块，行星和卫星代表各级设置。

![网页预览中的七个星系和中央黑洞](docs/preview.png)

## 打开网页预览

下载或克隆仓库后，用浏览器打开 [web/index.html](web/index.html)。无需安装依赖或启动服务器。支持 WebGL 2 的浏览器可以显示引力透镜和辉光效果。

网页使用 [模拟数据](web/js/data.js)，包含 7 个分类、96 个模块。设置保存在浏览器本地，不会修改游戏配置。

| 操作 | 效果 |
| --- | --- |
| 单击星系 | 展开分类 |
| 左键 / 右键 / 中键单击恒星 | 开关模块 / 打开设置 / 切换收藏 |
| 在星图上直接打字 | 搜索模块和设置 |
| 拖动星系或恒星 | 调整布局，按 Ctrl + Z 撤销 |
| Esc / 右 Shift | 逐级返回 / 开关界面 |

右上角的齿轮可以切换写实和全息风格、调整画质和动画，或锁定布局。

## Kotlin 游戏界面

[Cosmic 源码](src/main/kotlin/org/zhebushigudu/lover/loverreset/mod/gui/cosmic) 来自 LoverReset 的 `de53e60` 版本。它使用 Minecraft 1.21.11、JDK 21、Kotlin 2.4.0 和 Compose Desktop 1.10.3。编译和运行需要 LoverReset 提供模块、设置控件、Compose 宿主、GPU 预热和配置存储。这个仓库只包含 Cosmic UI 的相关文件，不能单独打包为 Fabric 模组。

| 入口 | 职责 |
| --- | --- |
| `CosmicClickGuiScreen.kt` | 管理界面生命周期、键鼠输入和设置侧栏 |
| `CosmicModel.kt`、`CosmicWorld.kt`、`CosmicController.kt` | 将模块映射到星图，计算轨道，处理搜索和导航 |
| `CosmicRenderer.kt`、`CosmicShaders.kt`、`CosmicGpu.kt` | 绘制星图、编译着色器并处理辉光等效果 |
| `CosmicStore.kt` | 将布局和收藏写入宿主的 `data/cosmic-gui.json` |

在对应版本的 LoverReset 中，保留相同的 `src/` 相对路径即可接入。宿主通过 `ComposeRuntime.prepareScreen(::CosmicClickGuiScreen)` 注册界面，调用 `CosmicGpu.prepare()` 预热，选择 `ClickGuiStyle.Cosmic` 时打开星图。

[CosmicBenchmark.kt](src/uiTest/kotlin/org/zhebushigudu/lover/loverreset/uitest/CosmicBenchmark.kt) 供宿主的客户端基准测试使用，需要测试世界和游戏渲染环境。

### 验证 Kotlin 编译

把 `CosmicUI` 和 `LoverReset` 放在同一父目录，在 `LoverReset` 目录中运行以下 PowerShell 命令。脚本只在本次构建中用本仓库的 Kotlin 文件替换宿主中的同名源码，保留宿主原文件。切换源码路径时关闭增量编译，避免复用旧缓存。

```powershell
.\gradlew.bat --no-configuration-cache -I ../CosmicUI/check.init.gradle "-Pkotlin.incremental=false" compileKotlin --rerun compileUiTestKotlin --rerun
```

构建日志应显示从 CosmicUI 载入了 14 个主源码文件和 1 个测试文件。此命令只编译，不启动游戏。

## 字体

Kotlin 版随附 M PLUS 2 的四种字重。字体版权归 The M+ FONTS Project Authors 所有，按 [SIL Open Font License 1.1](src/compose/resources/assets/loverreset/font/ofl.txt) 分发。
