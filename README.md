# 伏羲鹅

<img src="app/src/main/res/drawable-nodpi/fuxi_mark.png" width="88" height="88" alt="伏羲后天八卦图标">

伏羲鹅是基于 [小企鹅输入法 Android 版](https://github.com/fxliang/fcitx5-android/tree/57cb3517dc4da3c03030df84ce19188fc9b356e9) 的中文输入法。内置伏羲解码器、白霜拼音、五笔 86 和英文词库，使用本地 Student 小模型给整句候选排序。

可以试试输入 `wqvbPythonxiedaima`，对应「你好Python写代码」。

- 按键上滑或下滑输入上下标，长按可选同类标点。
- 点空格提交整句，沿空格键向左、右、上、下滑动可连续移动光标。
- 点击 ↻ 切换输入方案。虚拟键盘设置可分别关闭伏羲键盘和小模型。

## 构建 ARM64 调试版

准备 JDK 17、Android SDK 36、NDK 28 和 CMake 3.31.6，按[构建说明](FUXI.md#构建)安装所需工具，然后执行以下命令。

```bash
git clone https://github.com/cniv14/fuxi.git
cd fuxi
git submodule update --init --recursive -- lib
./gradlew -PbuildABI=arm64-v8a :app:assembleFxDebug
```

APK 位于 `app/build/outputs/apk/fx/debug/`。

[使用说明、模型与词库来源](FUXI.md) · [上游项目原说明](README.upstream.md) · [许可证](LICENSE)
