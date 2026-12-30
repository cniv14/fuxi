[主题包开发手册和可导入模板](HANDBOOK.md)

[网页权限、联网主题、PNG 纹理和 H5 整页面板](VISUAL.md) · 默认不授权，按版本单独选择。

[主题指南](INTERFACE.md) 介绍整包选择、配色、组件管理和无需预登记的 Studio 离线脚本。本文的网页审核要求适用于 WebView。

从 [创作指南与离线工具](CREATOR.md) 开始，试用独立图案、按键状态样式与可重复打包。

当前版本另见 [API 2 分模式布局、组合导出与离线 H5](API2.md)。下文专述兼容的 API 1。

# Glass 组合资源包 API 1

在「主题 → 导入主题」导入 ZIP。在「编辑 → 添加布局与组件」为布局、键帽、背景分别选择版本或使用本机设置，每类同时选一个版本。预览仅展示该包，未提供的布局使用默认字母页。再次打开键盘生效。删除某个版本会停用它的已选组件。主题库导入后自动选用，媒体和网页权限仍需另行开启。仅导入可信来源，CRC 不能验证作者身份。

## 试用

在仓库根目录按需执行以下命令，在本机制作示例 ZIP。压缩包直接包含 pack.json，不套文件夹。

```sh
(cd docs/packs/examples/aurora && zip -X ../aurora.zip pack.json scene.html scene.css scene.js)
(cd docs/packs/examples/nine && zip -X ../nine.zip pack.json)
(cd docs/packs/examples/stars && zip -X ../stars.zip pack.json)
(cd docs/packs/examples/orbit && zip -X ../orbit.zip pack.json touch.js)
```

试试同时选 nine 的布局、stars 的键帽、aurora 的画布。再切换到 orbit 查看四维正一百二十胞体。保留原 ZIP 以便迁移。包文件放在应用私有 noBackupFilesDir/fxpacks，下设 id-version 目录，选择记录独立于原皮肤和配置。卸载或清除应用数据会丢失安装状态。旧皮肤 ZIP 与组合资源包使用各自的导入按钮。

## 清单和边界

[JSON Schema](pack.schema.json) 定义字段和动作。使用 UTF-8，api 固定整数 1，version 为 1 到 999999999 的十进制正整数。整数不能写成 1.0。id 以小写字母起始，最多 40 个小写字母、数字、下划线或短横线。布局、键帽、背景至少一项。不接受未知字段、重复键、同版本覆盖或未引用文件。升级请递增 version，可保留旧版本回切。未来不兼容扩展应增加 api，并保留旧解析分支。

每个 ZIP 最多 34 MiB，解压总量 32 MiB，1–12 个根目录文件，最多安装 32 个版本。文件基名为 1–48 个小写字母、数字、下划线或短横线，以字母或数字开头。文本单文件最多 32 KiB。禁止目录、URI、远程资源、跨包路径。先在临时目录核对长度、CRC、清单、媒体和文件集合，完成后同卷改名。选择各组件时按已安装版本组合，无跨包依赖。

## 布局与键帽

* layout.preset 支持 nine、qwerty。或使用 [aurora 的 rows](examples/aurora/pack.json)。1–7 行，每行 1–14 键，weight 为相对行高 0.5–3，inset 为两端缩进 0–3。键可简写动作字符串或指定 tap、up、down、hold、width（相对宽 0.5–8）、before（前间距 0–4）。自定义页必须提供退格、空格、回车和 123。九宫格分组例如 `{"tap":"letters:abc","up":"2"}`。只允许 schema 中的原生动作，手势仍受输入法设置约束。
* 布局仅临时替换完整模式字母页。原数字页、编辑页、工具栏和极简布局保持独立。在键盘布局选择器选择原生布局或在编辑器应用修改会停用布局包。
* keys 的 face、pressed、ink 为 #RRGGBB，radius 为 0–24 dp 整数。marks 为左下角装饰，icons 为右下角 PNG 图标，例如 `"icons":{"a":"star.png","b":"star.png"}`。一张图可复用，单图 ≤64 KiB、每边 ≤128 像素，建议正方形透明底。原标签和动作保持。极简模式支持键帽，完整模式保留原透明度、裸键和玻璃设置。请自行检查对比度。

## 背景与联动

背景在完整模式允许动效的普通文本框使用，隐私模式、密码框等不运行包背景。示例 background 值如下。

* `{"type":"solid","id":"solid4"}` 复用原生动态引擎。solid4、solid8、solid12、solid20 对应 5、24、120、600 胞体，另有 cube4 和 solid6。
* `{"type":"image","src":"sky.jpg"}` 支持 JPG 和 PNG，单图 ≤6 MiB、每边 ≤4096、总像素 ≤600 万。使用原有壁纸适配与遮罩。
* `{"type":"video","src":"sky.mp4"}` 使用本地文件描述符、静音循环、隐藏暂停、结束释放。要求 ftyp 开头的 MP4，时长 ≤120 秒，每边 ≤1920。建议 H.264，解码能力取决于设备。播放失败可停用或换静态图。
* `{"type":"canvas","html":"scene.html","css":"scene.css","js":"scene.js"}` 可附加 src 静态底图。仅支持 [aurora](examples/aurora) 所示的声明式子集。HTML 只接受 `<canvas id="fx"></canvas>`，CSS 只接受 `:root{--base:#112243;--accent:#6AE7FF;}` 形式。JS 每行一条 `fx.on("press","ring");`，事件不可重复。严格匹配大小写、双引号、分号，行首尾空白可省略。无 WebView、DOM、JS 执行器、桥接、网络或存储 API。不能加载普通网页、函数、表达式、模块和第三方脚本。

| 事件 | 原生触发点 |
| --- | --- |
| show | 首次布局或重新可见 |
| resize | 画布尺寸变化 |
| theme | View 收到配置变化，重新创建视图时使用 show |
| press / release | 触摸按下、抬起或取消 |
| compose | 候选预览显示状态切换 |
| idle | 无其他动画时循环 |

效果为 pulse（扩散圆）、ring（圆环）、spark（八向粒子）。原生绘制器在触摸点或画布中心绘制，坐标不传给资源文件。没有输入文字、候选词、键码或事件返回值。可选写法 `fx.on("press","ring",480,65);` 同时指定持续时间（120–3000 毫秒）和扩散距离（短边的 5–100%）。默认单效果 650 ms、扩散 55%，最新匹配的事件替换前一个，约 30 帧每秒，隐藏时停止刷新。未注册 idle 时静止不重绘。动画层位于原生按键下方，不参与输入分发。

image、video、solid 背景也可添加 `"feedback":{"js":"touch.js","accent":"#FA994A"}` 字段，使用相同规则叠加触控动效，见 [orbit](examples/orbit)。背景本身不接收脚本指令。

## 扩展和验证

ResourcePacks 负责清单和能力白名单，KeyPage/KeyPainter 负责排版和键帽，LiquidScene 管理媒体与生命周期，PackCanvas 只消费原生视觉事件。增加效果时同步更新匹配规则、绘制分支、样例和负例，不增加任意代码回调。运行 `python3 -B tools/fuxi/check_packs.py -v`（需要 jsonschema）检查清单、内存 ZIP、源码规则及入口。此检查不运行 Android 代码。

设备回归建议：组合三个包并重启输入法，逐项切换和删除；验证原布局编辑、极简模式与密码框；导入损坏 ZIP、重复版本和含 fetch 的脚本，检查原选项保持；切换日夜模式和横竖屏，反复隐藏带视频的键盘并检查解码器释放。

[通用主题 · 与北极狐互通](PORTABLE.md)
