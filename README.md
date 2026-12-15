# 伏羲输入法

伏羲输入法是一个离线 Android 输入法。应用把伏羲并行译码器注册到 librime，内置白霜全拼、自然码双拼、五笔 86 和英文。键盘、控制中心和数据管理均在同一个应用中，不需要安装插件。

## 安装

从 [GitHub Releases](https://github.com/cniv14/fuxi/releases) 下载 ARM64 测试 APK。需要 Android 6.0 或更高版本的 64 位 ARM 系统。首次打开会进入四步使用引导。可跳过，以后在首页点「使用引导」重新查看。

本分支应用 ID 为 `cn.fuxi`。从 0.2.0-alpha.1「伏羲鹅」升级保留原数据。与早期 `org.fcitx.fcitx5.android.fx.debug` 分开安装，不能覆盖更新，也不会读取旧应用中的数据。当前版本使用调试签名，建议先在普通文本框试用。

## 输入

- 输入 `nihao` 或 `wqvb` 试打「你好」，输入 `wqvbPythonxiedaima` 试打「你好Python写代码」。
- 勾选「自然码双拼」后可试打 `nihk`（你好）、`vsgo`（中国）、`uijx`（世界）、`uurufa`（输入法）。
- 空闲时只显示一行工具栏。输入时整句在上方弹出，编码显示在对应词语上面。候选跟随末词，点编码或词语切换选词位置，点候选替换。空格提交整句，回车输入原码。
- 字母键上滑、下滑输入上下标或执行编辑动作，长按打开同组符号。空格向四个方向滑动可连续移动光标。
- 轻点「全角 / 半角」切换字母数字的宽度，长按切换标点全半角。上滑句号进入 Emoji，上滑逗号进入符号面板，点 ABC 返回。
- 点 ↻ 打开方案勾选页。齿轮打开控制中心，调色板调整主题。字体与布局页可以关闭按键和选词振动。

## 方案与数据

「输入方案」使用一组勾选框。勾选一项独用，勾选多项合并候选。自定义方案请选择可信的 Rime ZIP，成功后在同一列表勾选，支持整包导出。目录结构和限制见 [使用与开发说明](FUXI.md)。

「词频与学习」管理个人词库和隐私模式。自造词按实际编码器自动切分，五笔、全拼、自然码和各导入方案分开学习。「打字统计」按日、周、月、年或全部查看。「数据导出」只保存和导出选择样本或上屏整句，不在手机上训练。「模型推理」支持内置 Student 和兼容的 NPZ 检查点。「英文设置」有五种大小写规则。

## 从源码构建

使用 JDK 17、Android SDK 36、Build Tools 36.1.0、NDK 28.0.13004108、CMake 3.31.6。首次构建需要下载 Gradle 和依赖。

```sh
git clone --branch fuxi-mobile https://github.com/cniv14/fuxi.git
cd fuxi
git submodule update --init --depth 1
./gradlew :app:assembleDebug
```

默认输出 `app/build/outputs/apk/debug/app-debug.apk`。可以通过 `-PbuildABI=arm64-v8a` 指定目标架构。源码归档如已包含 prebuilt 文件，可跳过初始化子模块。
