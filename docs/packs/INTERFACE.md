# 主题指南

## 选择和编辑

1. 在设置打开「主题」。新安装默认「系统内置」。升级后保留原皮肤、本机布局和已启用的包组件。已有独立组件时显示「自定义组合」。
2. 点「导入主题」选择可信 ZIP。安装后在「选择主题」点选版本才整包应用。没有提供的组件回到本机设置。点「配置 → 配色」查看预设，选择会按版本记住。「沿用原设置」取消颜色覆盖。重新打开键盘查看效果。
3. 点「编辑」切换完整或极简模式、调整配色，或进入「添加布局与组件」。分别为完整字母页、极简 26 键、极简九宫格和通用数字页选择已安装的布局。键帽、图案、H5键面、背景可以来自不同版本。每项都能切回「使用本机设置」。背景用于完整模式普通输入框。本机布局编辑器独立保存。
4. 在「添加布局与组件 → 已安装的主题」点版本可预览单包、管理网页权限或删除。删除会清除对应选择、授权与上次撤销记录。旧版皮肤 ZIP 请用本页下方「旧版皮肤迁移」，导入会替换原有本机皮肤和布局，先导出备份。
5. 「编辑」可撤销上一次整包、组件或配色切换。撤销不还原本机编辑器、旧皮肤导入或其他设置。切换整包前可用「另存主题 ZIP」保存组合，重新导入即成为独立版本。导出只包含已选包组件、引用文件、当前日夜配色及来源包其他预设，当前配色作为默认。总数超过 16 时先选包内预设。不会导出个人布局、权限、生成图片缓存或输入数据。安装目录不随配置备份迁移，请保留 ZIP。

## 创作示例

在仓库根目录执行，输出文件需尚不存在。工具只校验和封装文件，不执行模板。

```sh
python3 -B tools/fuxi/pack.py pack docs/packs/examples/harbor harbor.zip
python3 -B tools/fuxi/pack.py pack docs/packs/examples/terrace terrace.zip
```

[Harbor](examples/harbor/pack.json) 展示四个页面与多套配色。沿用 [API 2 的 pages 和动作约束](API2.md)，支持只提供配色。themes 可省略，存在时为 1–16 个对象。name 在包内唯一，限 1–24 个汉字（ 一 至 鿿 ）、英文字母、数字、下划线或短横线。defaultTheme 指向其中一个名称，缺省取首项。day 为九个 #RRGGBB，night 同格式，省略时沿用 day。顺序为整句背景、候选背景、候选文字、选中底色、强调色、五笔、拼音、英文、原文。极简模式后三个键面角色按其原生语义映射。显式键帽样式和模板底图可覆盖对应颜色。无 themes 的旧包仍可使用系统配色列表。新增字段需要新版客户端，更新内容请递增 version。

## 任意作者的离线 Studio 模板

[Terrace](examples/terrace/pack.json) 包含[背景](examples/terrace/dunes.html)和[整页键面](examples/terrace/tiles.html)。导入并选择后，在该版本「网页权限与联网」分别点「授权生成 · 离线背景」和「授权生成 · 离线键面」。背景在完整模式查看，示例键面在极简 26 键查看。按版本和内容指纹授权，撤销会删除对应生成图。升级需重新确认。

- background.type 为 studio，或 keyHtml.engine 为 studio。src 指向包内 UTF-8 HTML。只提取一个小写无属性的 `<style>:root{--ink:#123456;}</style>` 和一个 `<script>` 块。支持 1–24 个唯一颜色变量，名称匹配 `--[a-z][a-z0-9-]{0,23}`。其他页面标记不参与绘制。
- 脚本定义同步函数 `paint(w,h,colors,cells,options)`。colors.ink 对应 --ink。整页 panel 取 full、minimal9、minimal26 或 numbers。cells 仅含包内或内置布局的静态 [左,上,宽,高]，没有标签或键值。背景和未指定 panel 的双状态键帽接收空数组。
- 整页和背景尺寸为 960×400，双状态键帽为 192×96，左右各 96×96 表示普通和按下。返回 1–256 条 [左,上,宽,高,圆角半径,"#RRGGBB"]，使用非负整数，宽高大于零，矩形不得越界，圆角不超过短边一半。结果上限 32768 字节。
- 仅在设置页使用 AndroidX JavaScriptSandbox 执行一次，要求 Android 10 以上及支持隔离终止、堆限制和结果限制的提供程序。堆上限 16 MiB，等待执行结果最多 2 秒。没有浏览器 DOM、原生桥、网络、输入事件或候选数据。原生层生成静态 PNG。设备不支持或失败时保留原生显示，不改用 WebView。不要直接用 Node 运行陌生模板。
- 实时 WebView 动画仍需[源码审核](CREATOR.md)。默认断网、无输入反馈。只有审核网页背景可声明 [HTTPS 素材](VISUAL.md)，例如在 theme 类型的声明中加 `"assetPath":"/brand/dusk.json"`。路径以 / 开头，最多三级目录，每段 1–32 字符，文件主名 1–40 字符，只用小写英文字母、数字、下划线和短横线。后缀按类型为 .txt、.json 或 .png。授权后须手动刷新，服务器可看到 IP、请求时间及路径，独特路径可能用于跟踪。不要在路径里放个人标识。撤销联网会清除素材缓存。脚本不能发起请求。

离线检查用 `python3 -B tools/fuxi/test_interface.py` 和 `node tools/fuxi/check_terrace.js`。后者仅检查仓库示例的绘制指令。设备上还需验证恢复、撤销、授权、沙箱超时、敏感字段回退和原生命中区域。

## 注册配置与效果

[波纹](examples/wave/pack.json)和[上浮](examples/rise/pack.json)可单独安装并从「编辑 → 添加布局与组件 → 效果」组合。API 2 顶层 effect 选 wave 或 rise，缺省无效果。上浮图案为固定星标。原生层处理动画，隐私字段不播放，不将输入传给主题。

可选 controls 声明 1–16 项。每项有唯一 id（小写英文字母起始，允许数字与下划线，最长 24）、label、type、整数 default，可附 help 和 visibleIf（引用前面的开关 id）。switch 取 0 或 1，slider 需要整数 min、max、step，范围 0–10000 且端点和默认值须对齐。enum 与 color 提供 2–16 项 choices，default 从 0 索引，颜色用 #RRGGBB。保留 enabled 开关、duration 时长滑块（100–900 毫秒）、motion 枚举（波纹、上浮）、tint 颜色供原生效果读取。配置页可预览和重置，参数按主题版本保留。另存会将当前值写为新默认，多个配置源有冲突时拒绝合并。

Studio 的第五个参数 options 仅包含本主题声明的配置，枚举和颜色传选中的字符串，其余传整数。修改后需在网页权限中撤销并重新生成静态图。已审核实时网页不读取这些配置。

## 自动识别

「主题 → 导入主题」接受伏羲 API 1/2 ZIP、无外部文件的清单 JSON、fuxi.v1 配色 JSON，以及 UTF-8 [同文 YAML](fixtures/sample.trime.yaml)。原始文本单独保存在应用私有目录，删除版本时清理，不随组合导出。点已安装版本可重看转换报告。旧 skin.json 皮肤包请走旧版皮肤迁移，避免误覆盖。

同文适配依据 [Trime 官方配置](https://github.com/osfans/trime/blob/develop/app/src/main/assets/shared/trime.yaml)。仅接受 512 KiB 内的原始文本，识别 style 和 preset_color_schemes 两级缩进表，读取前 16 套有 back_color 与 candidate_text_color 或 text_color 的十六进制颜色。忽略八位色值的 alpha，键帽取首套。仅在 preset_keyboards.qwerty.keys 的单字母 click 顺序完整匹配时映射标准 26 键。不会解析 YAML 标签、执行脚本、展开引用或导入自定义动作、字体、图片。其他格式需提供可核对的原始样例。
