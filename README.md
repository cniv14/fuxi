# 伏羲鹅

伏羲鹅是一个离线 Android 输入法。应用把伏羲并行译码器注册到 librime，默认支持白霜全拼、五笔 86 和英文混输。键盘、控制中心和数据管理均在同一个应用中，不需要安装插件。

## 安装

从 [GitHub Releases](https://github.com/cniv14/fuxi/releases) 下载 ARM64 测试 APK。需要 Android 6.0 或更高版本的 64 位 ARM 系统。打开伏羲鹅，依次点「启用输入法」「切换到伏羲鹅」，再在首页试打。

本分支应用 ID 为 `cn.fuxi`。与早期 `org.fcitx.fcitx5.android.fx.debug` 分开安装，不能覆盖更新，也不会读取旧应用中的数据。当前版本使用调试签名，建议先在普通文本框试用。

## 输入

- 输入 `nihao` 或 `wqvb` 试打「你好」，输入 `wqvbPythonxiedaima` 试打「你好Python写代码」。
- 上方显示编码和整句预览，下方显示可点选的词组。点已固定的词可以重新编辑。点空格提交整句，回车上屏原码。上滑 123 发送 Tab，组词中用于固定当前词。
- 字母上滑、下滑输入键帽标记的符号或执行编辑动作。长按打开同组标点，沿空格向左、右、上、下滑动可以连续移动光标。
- 点 ↻ 轮换方案，长按展开可横滑的完整列表。点齿轮打开控制中心，点调色板调整主题。设置页提供八套配色、候选预览、字体、字号、颜色、布局和自选背景。

## 方案与数据

「输入方案」可开关混输词库、导出内置词表、导入 Rime 方案。支持 ZIP、同时选择多个 YAML 文件、独立词典和 TSV。复杂的方案请将依赖与词典一并打包，目录结构和限制见 [使用与开发说明](FUXI.md)。

「词频与学习」管理个人词库和隐私模式。「打字统计」按日、周、月、年或全部查看。「数据导出」只保存和导出选择样本或上屏整句，不在手机上训练。「模型推理」支持内置 Student 和兼容的 NPZ 检查点。「英文设置」有五种大小写规则。

## 从源码构建

使用 JDK 17、Android SDK 36、Build Tools 36.1.0、NDK 28.0.13004108、CMake 3.31.6。首次构建需要下载 Gradle 和依赖。

```sh
git clone --branch fuxi-mobile https://github.com/cniv14/fuxi.git
cd fuxi
git submodule update --init --depth 1
./gradlew :app:assembleDebug
```

默认输出 `app/build/outputs/apk/debug/app-debug.apk`。可以通过 `-PbuildABI=arm64-v8a` 指定目标架构。源码归档如已包含 prebuilt 文件，可跳过初始化子模块。
