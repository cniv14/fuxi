# 伏羲鹅 · Android

基于 [fxliang/fcitx5-android](https://github.com/fxliang/fcitx5-android) 的 57cb3517dc4da3c03030df84ce19188fc9b356e9。主应用直接加载伏羲 C++ 解码器、离线词库和本地模型，无需安装 Rime 插件。桌面图标沿用伏羲 `windows/brand.rc` 指定的青蓝后天八卦。

## 安装与使用

在 Android 6.0 及以上的 ARM64 设备安装 APK，在系统键盘设置中启用「伏羲鹅」，再切换到它。此调试包使用 `org.fcitx.fcitx5.android.fx.debug`。同包名、不同签名的安装包无法覆盖安装，请先备份已有数据。

- 默认「全拼五笔」支持混输。点击 ↻ 轮换混输、五笔、全拼、英文，长按 ↻ 直接选方案。齿轮打开虚拟键盘设置，可以关闭伏羲键盘或小模型。
- 轻点字母打编码，上滑取上标，下滑取下标。长按字母或逗号、句号打开同组符号，滑到上方符号松手，或松手再点选。符号原样上屏。
- 上滑逗号打开符号面板，上滑句号打开 Emoji。下滑 Z、X、C、V 对应撤销、剪切、复制、粘贴。
- 编码小字按输入方案着色。点候选确认当前词，点已锁定的词重新选择。上滑 123 发送 Tab 锁词，上滑 H 用分号分段。回车提交原码，空格提交整句。无编码时轻点空格打空格。
- 空格四向滑动会先提交未完成的整句，然后向编辑器发送连续方向键。不同应用对上下移动的支持不同。
- 数字、电话、密码、网址和邮箱等输入框保留小企鹅原键盘。背景可在主题中自行选择。

## 构建

源码归档包含主应用使用的 lib 子模块、预编译依赖及生成后的词库和模型。若在 Git 检出目录中操作，可用 `git submodule update --init --recursive -- lib` 补齐主应用依赖。独立的非必需插件未打包其子模块。

Linux 需要 JDK 17、Android SDK 36、Build Tools 36.1.0、NDK 28.0.13004108、CMake 3.31.6、extra-cmake-modules、gettext 和 AppStream 的 ITS 规则。解压后在项目根目录执行以下命令。显式指定版本和提交号可在没有 .git 的源码归档中构建。

```bash
./gradlew -PbuildABI=arm64-v8a -PbuildVersionName=0.1.3-fuxi -PbuildCommitHash=57cb351 :app:assembleFxDebug
```

APK 输出到 `app/build/outputs/apk/fx/debug/`。本机构建使用 Gradle 9.6.1。可在 Linux 设置 JAVA_HOME、GRADLE_HOME 和 JSON_JAR（org.json:json:20250517）后运行 `tools/fuxi/smoke.sh`，测试真实 JNI、词库、模型和手势逻辑。

## 数据和移植范围

- 伏羲核心来自 fuxi..7z 中的 core.cpp、style_model.h 和 fork/learned_phrases.h。Android 适配层在 app/src/main/cpp/fuxi 与 input/fuxi 下。手机端采用原生候选栏和设置页。Windows TSF、WPF 配置中心、个人学习库、训练器和 Qwen 服务不包含在 APK 中。
- 极点五笔 86 来自附件 vendor/wubi86-jidian（MIT）。[白霜拼音](https://github.com/gaboolic/rime-frost/tree/fa324e58fc2df99e19c903c33b37c98ab6cc0132) 使用 cn_dicts 下的 8105、41448、GB18030-2022、base、ext、others 和 corrections 七张表。未包含可选的腾讯和细胞词库。英文来自 [Rime Ice](https://github.com/iDvel/rime-ice/blob/main/en_dicts/en.dict.yaml)。白霜和 Rime Ice 的 GPLv3 许可文本及五笔许可文本在 app/src/main/res/raw 下。
- 用 `python tools/fuxi/compile_dicts.py 伏羲源码目录 en.dict.yaml 白霜目录` 可以重建词表。源文件和生成结果的校验值在 tools/fuxi/manifest.json。白霜索引含 1,323,894 条编码记录，含带音节边界的编码变体，按需映射读取。
- 本机模型来自第二个附件 run-20261214-133100-943615/student.npz，SHA-256 为 cb2037934bd6c97b934c2cf03b6caadc5236242f52f6022d4ac129ec2da35c77。使用 `python tools/fuxi/convert_student.py student.npz`（需要 NumPy）转换为四阶 Student 参数。Kotlin 移植了 student.py 的特征提取和前向计算，对最多八个整句候选排序。模型参数随 APK 本地加载，不在手机上训练。
