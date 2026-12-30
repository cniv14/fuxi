# 伏羲主题包开发手册

适用于本分支 Glass 34.9 之后的源码。已发布的 34.9 不认识顶层 `feedback`，也可能拒绝含布尔值的外观字段。向旧版分发请保留兼容副本。

[快速开始](#快速开始) · [默认包与继承](#默认包与继承) · [键盘与配色](#键盘与配色) · [反馈配方](#反馈配方) · [媒体与脚本](#媒体与脚本) · [发布与排错](#发布与排错) · [清单字段索引](#清单字段索引)

## 快速开始

下载 [最小包](templates/starter.zip) 或 [组合包](templates/showcase.zip)，在「主题 → 主题库」点右上角导入图标，选择 ZIP。普通伏羲包会自动选用并打开编辑页。点「配色、反馈与参数」进入配置，也可点主题行的齿轮。重新展开键盘查看。回到主题库点「经典」或「极简」即可还原。旧皮肤 ZIP 有覆盖风险，先备份再确认。

最小包只需要一个 UTF-8 文件，可以直接导入 JSON。以下示例仅替换完整模式字母页。

```json
{"api":2,"id":"starter","version":1,"pages":{"full":{"preset":"qwerty"}}}
```

[组合包源码](templates/showcase/pack.json) 从共用示例 boreal 扩展，包含四页、日夜配色、键面、空格图案、参数、三层网页、短音与两种手感。特意关闭键框，省略动效列表。试着在配置中选「果冻」，再点「自定义 → 雨滴 → 试按振动」。通用媒体需单独开启。

```text
showcase/
  pack.json                唯一入口
  sky.jpg                  background.src
  base.html                media.base
  surface.html             media.surface
  overlay.html             media.overlay
  seal.png                 media.stamp
  click.wav                media.tap
```

在仓库根目录用 Python 3 标准库执行。输出必须是新路径。改好 id 或递增 version 再导入，避免与已安装版本冲突。

```sh
python3 -B tools/fuxi/pack.py unpack docs/packs/templates/showcase.zip my-theme
python3 -B tools/fuxi/pack.py validate my-theme
python3 -B tools/fuxi/pack.py pack my-theme my-theme.zip
python3 -B tools/fuxi/pack.py validate my-theme.zip
```

普通单卷 ZIP，直接打包文件，不能含外层文件夹、子目录、符号链接、绝对路径、隐藏文件、无用资源或重名项。根目录 1–12 文件，压缩包 ≤34 MiB，解压合计 ≤32 MiB。文件名匹配 `[a-z0-9][a-z0-9_-]{0,47}` 加小写扩展名 json/png/jpg/mp4/html/css/js/wav。清单 ≤32 KiB，嵌套深度最多 8（根为 0），禁重复键、null、未知字段。不能用 1.0 代替整数。CRC 校验不证明来源可信。

导入前会核对 ZIP 本地文件头与中央目录的压缩标志、方法、CRC 和长度，拒绝数据重叠、越界或分卷。流式写入时可按 ZIP 规范设置数据描述符标志并在本地头预留零值。遇到不匹配提示，请从原始素材重新打包。

## 默认包与继承

[内置包](../../app/src/main/assets/defaultpack/pack.json) 同时随 Full 和 Lite 提供。它使用公开 API 2 清单。渲染器只解释受限数字、枚举和原生动作。默认包声明经典与极简日夜色、四个页面预设、键帽和轮盘样式、三套键帽配方与三套触觉建议。客户端缓存解析结果，保留原生预设库和紧急回退。

| 情况 | 实际处理 |
|---|---|
| 缺少 themes | 新选用时采用内置包经典日夜色。已保存的用户配色优先。非空 themes 整组使用，未写 night 复制本组 day |
| 缺少 appearance 子项 | 读取顺序为本机已保存值（含已应用的作者字段）、内置包、原生回退。false 和 0 优先。缺省值不再写进偏好。之前版本已落盘的值保留 |
| 缺少 feedback.motions 或 taps | 两个列表分别回退到内置包，显式 [] 表示不提供该类预设。列表整体替换，不按序号混拼。配置显示来源，可改用内置包再恢复作者预设 |
| 缺少布局页、背景、图案或键面 | 保留原生回退，按页或组件切换。独立 pattern 整体优先于键帽内置图案。不会从上一个主题借用文件 |
| 缺少脚本、媒体或权限 | 不添加、不授权。内置默认包按 APK 路径读取，导入同名 id 不能覆盖它。每个资源仅解析所属包根目录，导出按来源复制并处理同名冲突 |

### 默认值维护与排错

- 修改内置包只需编辑 APK 资源 defaultpack/pack.json 并更新回归基线。不要把它作为用户的覆盖包导入。经典用 defaultTheme 指定的九色表。极简由内置包名为「极简」的色表提供，前八位依次为背景、键面、文字、功能键、强调、按压、阴影和提示，第九位预留。此映射仅用于内置极简回退。用户导入的配色使用下文标准九色语义，不能通过同名配色替换内置资源。
- 完整模式已有的自定义布局优先保留。无自定义时从 pages.full 与 pages.numbers 取预设。极简取 minimal26 或 minimal9，并保留极简专用数字键、工具栏和手势。用户选中的包页面仍按既有组件优先级覆盖相应页。内置包的 pages 只填 preset，导入包也可填 rows。
- 保存配置到工作区或导出伏羲主题时，完整模式已保存的全键盘、九宫格和标准数字页会用相应 preset 覆盖包内旧页。未保存布局时沿用包内页面，极简页独立保留。通用主题导出仍不携带布局。
- 默认包包含轮盘样式和动作顺序。只有已启用轮盘的场景才使用它们。导入包缺 wheel 时仍不自动打开轮盘。glass_wheel 默认随 liquid，轮盘颜色由当前皮肤计算，候选边距保留旧版迁移规则。未声明的权限、资源和原生输入设置不会跨包复制。
- [安静示例](templates/quiet.json) 可作为单文件清单导入。应无键框和渐变，候选及符号轮盘关闭，配方列表为空，仍可手动调节全局振动。word_wheel 空串按原语义使用原生动作集合，不等于关闭轮盘。删除 feedback 后再次导入时需递增版本，此时应恢复内置建议。

没有 extends 路径、递归继承或任意偏好写入。空列表仅适用于允许为空的字段，如 feedback.taps。themes 不能空，motions 不能用 false 表示。用户关闭振动、交互或联网的决定始终独立于清单。

## 键盘与配色

从 0.2.0beta0 开始，写入主题配置、建立工作室副本和导出组合时，若当前配色与原预设同名但日间或夜间颜色不同，会保留原预设并给当前配色追加 -1、-2 等编号。相同配色再次保存会复用已有编号。达到 16 套时，请先选用已有预设或精简配色。

必填 api、id、version。id 以小写字母开始，最长 40 个小写字母、数字、下划线或短横线。version 为 1–999999999，按 id 和版本并存，不覆盖。至少提供一个有效组件。API 1 支持 layout、keys、background。API 2 接受旧 layout 作为 full，禁止同时写 pages.full。仅有 controls 或 media 时请加一套 themes。按用途选择以下组件，不必全部出现。

- pages 每页选 preset 或 rows。full 支持 qwerty/nine，minimal26、minimal9、numbers 预设分别为 qwerty、nine、numbers。每页 1–7 行，每行 1–14 键。行高权重 weight 默认 1，左右 inset 默认 0。键宽 width 默认 1，前距 before 默认 0。字符串键等价于 tap 对象。up、down、hold 默认无动作，wheel 为 2–16 个原生动作。极简模式遵循自身手势设置。
- 字母页必须有退格、半角空格、回车、123。极简 26 需含 a–z，九宫需含 letters:abc 至 letters:wxyz 八组。数字页需 0–9、ABC、退格、回车。动作和范围见下表及 [布局示例](examples/pages/pack.json)。不能运行命令。
- themes 每套 name 唯一，day 九个 #RRGGBB 依次为整句背景、候选背景、候选文字、选中底色、强调色、五笔、拼音、英文、原文。defaultTheme 默认首套名称。keys 独立指定 face、pressed、ink、radius，pressedInk 默认 ink，styles 按主动作匹配，每条需完整样式。marks 左下角，icons 右下角透明 PNG，每张 ≤64 KiB、每边 ≤128。pattern 可增加 pressedMarks 和 tint，未指定 tint 用键文字色。
- appearance 调节高度、边距、圆角、透明度、渐变与玻璃开关。night/gradient 等为带斜线的单个键名。wheel 对象启用完整模式轮盘，word_wheel 用逗号分隔 Raise、Pin、Pick、Lower、Forget、Reset，少于两个有效不同动作回退全部。颜色整数为有符号 ARGB。省略的其他值沿用客户端设置。
- controls 可注册 1–16 个选项，唯一 id、label、type 和整数 default 必填。help 是说明，visibleIf 只能引用前面的 switch。switch 用 0/1，slider 的 min/max/step 与默认值须对齐。enum、color 的 choices 使用从零开始的索引。effect 可选 wave/rise，enabled 默认开启，duration 默认 335 ms，motion 索引 0/1，tint 取选中的颜色。其他自定义项需要 Studio paint 主动使用。详见 [主题参数](INTERFACE.md#注册配置与效果)。

## 反馈配方

顶层 feedback.version 必须是整数 1，至少提供一个列表。每组最多三项，同组 name 唯一。建议使用短名称。与 background.feedback 的事件规则不同。

```json
{"api":2,"id":"drop","version":1,"feedback":{"version":1,
 "motions":[{"name":"微弹","cycles":10,"bounce":48,"shine":"soft","edge":75,"drift":12}],
 "taps":[{"name":"轻点","ms":9,"strength":42}]}}
```

每个配方的字段全部必填。动效只改变绘制，不移动触控区域。360 ms 内归一时间 t 从 0 到 1，形变为 sin(t × cycles) × (1−t)² × bounce/100。cycles 为相位跨度（弧度），bounce 为幅度百分值。shine 选择 sharp 窄高光、soft 宽高光、none 无高光和描边。edge 为百分之一 dp，0 关闭边线。drift 为高光纵移相对键高的百分值，乘以形变。动效默认关闭，按主题记忆，低内存或系统关闭动画时降级。

振动由用户在「配置 → 振动手感」选择关闭、系统默认或自定义。ms 为 4–40 毫秒，strength 为 1–100%。点预设复制到全局，可再拖动滑块或点数值输入。导入不会自动改手感。刻度按 65%、长按按 125% 调整时长和力度，再限幅，自定义脉冲至少间隔 60 ms。Android 8 以下回退系统反馈，无振幅控制时只调时长。系统触感关闭、节电或无马达时可能无反馈。没有网页振动事件或连续波形接口。

## 媒体与脚本

| 入口 | 行为和约束 |
|---|---|
| background.type=solid | id 选择原生动态背景，含 solid4/8/12/20。image 用 JPG/PNG ≤6 MiB、每边 ≤4096、总像素 ≤600 万。video 用本地静音 MP4 ≤120 秒、每边 ≤1920，隐藏暂停 |
| canvas 或上述背景的 feedback | [受限画布规则](README.md#背景与联动)。每行一条 `fx.on("press","ring",480,65);`，事件 show/resize/theme/press/release/compose/idle，每种限一次。形状 pulse/ring/spark，时长 120–3000 ms 默认 650，距离 5–100% 默认 55。仅原生解释 |
| background.type=studio、keyHtml.engine=studio | [第三方创作](examples/terrace/pack.json)。授权后设置页隔离调用 paint(w,h,colors,cells,options)，返回 1–256 个矩形 [左,上,宽,高,圆角,颜色]。无 DOM、联网或键值。静态生成，改参数后需重新生成。Android 10+ 且需兼容沙箱 |
| background.type=html | [审核模板](examples/tide/pack.json) 用 window.fxReady 和单向 fx 事件。基础 show/hide/theme.dark 和浏览器 resize。授权后 press/release 配对限频、compose.active。无真实文字、候选、键码、位置、焦点和输入命令 |
| keyHtml | src、ink、pressedInk 必填。无 panel 为双状态键帽，有 panel 为单个目标页。审核整页模板用 fxPanel 生成 960×400 位图。几何不匹配、安全字段或失败回退原生。详见 [视觉 API](VISUAL.md) |
| media.version=1 | 至少一个角色，单文件 ≤32768 字节。base/surface/overlay 为本地 HTML，stamp 为 ≤128×128 PNG，tap 为标准 44 字节头单声道 PCM16 WAV，8–48 kHz，≤0.5 秒。opacity 默认 65，volume 默认 30。使用开关默认关闭。未审核网页只保留，不执行 |

[浅海和鸢尾](PANEL.md) 的 PolarUI 版本与清单 api 分开。接管键区外观需离线预览确认，输入、手势、候选、应急恢复仍属原生。受控 Polar 兼容事件见该章，不提供北极狐旧运行时全部消息。单网格演示不等于完整 Cubism。

网页运行、交互与联网按内容授权。联网单独授权、默认关闭，与网页交互反馈互斥。仅审核背景可声明 paletteHost，assetKind 默认 color，也可选 theme 或 image。用户手动刷新，原生代理只读 HTTPS，固定路径或受限 assetPath。服务器可见 IP、请求时间和路径。脚本不能自行请求。撤销联网清缓存，另一权限不会自动恢复。[路径、类型和大小](VISUAL.md#授权-https-资源) 与 [事件详情](API2.md#单向接口)。

## 主题与键盘模式

选中导入主题后，在「主题 → 编辑 → 键盘模式」选择完整或极简。极简模式下可选 26 键或九宫格。切换模式保留当前配色和已组合的组件，不用切换到内置主题。重新展开键盘生效。极简工具面板的「完整模式」也会更新这个选择。可在编辑页撤销上次模式切换。

完整或极简的选择按导入主题的 id 和版本保存在本机，新版本首次选用仍为完整模式。26 键与九宫格偏好、极简明暗设置沿用原先的全局设置。模式不写入导出包。已有完整布局不会阻止极简页面生效。重新点选整包仍按包内声明选择组件，若需保留混搭请先另存。

## 编辑目录与重新导入

在「主题 → 编辑 → 主题目录」查看当前可编辑副本的路径。删除已安装版本会移除私有快照、选择和本机权限，保留编辑目录供找回未发布的修改。重新导入相同 id 和版本时，若同名目录已存在，新副本会另建带随机后缀的目录。请以编辑页显示的路径为准。旧副本不会自动合并，确认不再需要时可自行清理。卸载应用前请另行备份。

「重新载入」只读取当前版本的目录，拒绝链接目录和链接文件。新内容通过校验后先撤销旧授权，再替换私有快照。替换失败时可能需要对旧版本重新授权。

## 组合与回读检查

- API 2 可同时使用旧 layout 和 pages 下的其他模式页。完整导出时仅将 layout 转为 pages.full。下面这个清单导出后应保留三页，完整九宫、极简 26 和数字页分别使用自己的预设。不要同时写 layout 与 pages.full。
- 极简模式暂时隐藏轮盘。编辑页的添加或移除决定主题是否保留完整模式轮盘。另存主题、写入配置、工作室复制不会因为当前正在使用极简模式就移除该组件。通用导出仍省略轮盘。
- 「写入配置」会更新目录清单中的已保存参数、媒体音量和不透明度。参数按 id 和控件定义核对，目录中已更换类型或选项的控件不会套用旧值。重新载入会重置网页授权。工作室副本同样保留媒体数值，不复制启用开关。已有 16 套配色时，先选已有配色再生成副本，避免添加第 17 套挤掉原预设。
- AI 工作室和手动源码编辑共用一次撤销。新修改先在独立缓存目录校验，通过后才切换预览。重复提交相同源码不会消耗撤销机会。失败时保留当前版本和上一步，关闭工作室会清理临时版本，需要长期保留时请先另存。

```json
{"api":2,"id":"mixed-pages","version":1,"layout":{"preset":"nine"},"pages":{"minimal26":{"preset":"qwerty"},"numbers":{"preset":"numbers"}},"wheel":{"wheel_scale":105}}
```

## 发布与排错

1. 先校验，再用「导入主题」测试。出现拒绝时检查外层目录、文件引用、大小、旧版未知字段、重复 id 版本及控件步长。手机还会检查实际媒体、解码器和沙箱，命令行通过不保证设备支持。
2. 在「配置」试按键帽与振动，分别检查日夜、极简 9/26、完整和数字页。背景优先在普通文字框完整模式检查。若底层不可见，检查实心键面遮挡、权限和当前布局。只用虚构文字做演示。
3. 「编辑 → 另存主题 ZIP」生成新 id、版本 1。包含选中组件、主题内编辑的布局、当前配色、参数、作者反馈声明和媒体设置。缺省反馈仍随接收端内置包，已写入的样式可固化。不会带走本机授权、个人振动强度、词库和密钥。先另存再重新导入，复查参数并重新授权。原始工程仍应单独保留。
4. 「导出通用主题 · 北极狐」生成[通用子集](PORTABLE.md)，保留基础键帽、配色、参数、效果、通用媒体和合规静态背景，省略反馈预设、原生布局、独立图案和高级选择器。不要把完整示例直接当双端通用格式。北极狐 wallpaper.json 不是 pack.json。
5. [同文、同文增强版、中文兔和小狐狸转换](INTERFACE.md#自动识别) 仅静态提取可识别字段。中文兔使用主题 main.lua 和 styles 下的配色，不执行 Lua，不迁移动态函数、认证配置或任意动作。请看导入报告，转换不保证无损。
6. 回归执行 `python3 -B tools/fuxi/test_pack.py`，再执行 `python3 -B tools/fuxi/check_packs.py`（需 jsonschema）。字段索引通过 `python3 tools/fuxi/pack_fields.py` 更新。生产入口见 [ResourcePacks.kt](../../app/src/main/java/cn/fuxi/input/fuxi/ResourcePacks.kt)。

## 清单字段索引

由 tools/fuxi/pack_fields.py 生成。pack 为根，[] 为元素，* 为映射键，圆括号为备选分支序号。定义名在各表下部。必填只针对所在分支，互斥、跨字段约束和缺省行为见正文及对应 Schema。

### [API 2](pack2.schema.json)

字段路径 | 类型和约束 | 在父项中必填
---|---|---
`pack` | `对象 · dependentRequired={"defaultTheme":["themes"]}` | 是
`pack.feedback` | `对象 · minProperties=2` | 否
`pack.feedback.version` | `const=1` | 是
`pack.feedback.motions` | `数组 · maxItems=3` | 否
`pack.feedback.motions[]` | `对象` | 否
`pack.feedback.motions[].name` | `字符串 · pattern="^[一-鿿A-Za-z0-9_-]{1,8}$"` | 是
`pack.feedback.motions[].cycles` | `整数 · minimum=0 · maximum=20` | 是
`pack.feedback.motions[].bounce` | `整数 · minimum=0 · maximum=120` | 是
`pack.feedback.motions[].shine` | `字符串 · enum=["none","sharp","soft"]` | 是
`pack.feedback.motions[].edge` | `整数 · minimum=0 · maximum=200` | 是
`pack.feedback.motions[].drift` | `整数 · minimum=0 · maximum=30` | 是
`pack.feedback.taps` | `数组 · maxItems=3` | 否
`pack.feedback.taps[]` | `对象` | 否
`pack.feedback.taps[].name` | `字符串 · pattern="^[一-鿿A-Za-z0-9_-]{1,8}$"` | 是
`pack.feedback.taps[].ms` | `整数 · minimum=4 · maximum=40` | 是
`pack.feedback.taps[].strength` | `整数 · minimum=1 · maximum=100` | 是
`pack.media` | `对象` | 否
`pack.media.version` | `const=1` | 是
`pack.media.opacity` | `整数 · minimum=0 · maximum=100` | 否
`pack.media.volume` | `整数 · minimum=0 · maximum=100` | 否
`pack.media.base` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}\\.html$"` | 否
`pack.media.surface` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}\\.html$"` | 否
`pack.media.overlay` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}\\.html$"` | 否
`pack.media.stamp` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}\\.png$"` | 否
`pack.media.tap` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}\\.wav$"` | 否
`pack.api` | `const=2` | 是
`pack.id` | `字符串 · pattern="^[a-z][a-z0-9_-]{0,39}$"` | 是
`pack.version` | `整数 · minimum=1 · maximum=999999999` | 是
`pack.keys` | `对象` | 否
`pack.keys.face` | `见定义 color` | 是
`pack.keys.pressed` | `见定义 color` | 是
`pack.keys.ink` | `见定义 color` | 是
`pack.keys.radius` | `整数 · minimum=0 · maximum=24` | 是
`pack.keys.icons` | `对象 · propertyNames={"$ref":"#/$defs/action"}` | 否
`pack.keys.icons.*` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]png$"` | 否
`pack.keys.marks` | `对象 · propertyNames={"$ref":"#/$defs/action"}` | 否
`pack.keys.marks.*` | `enum=["★","☆","♥","◆","●","▲","✦","☀","☁","♫","✓","✿"]` | 否
`pack.keys.pressedInk` | `见定义 color` | 否
`pack.keys.styles` | `对象 · propertyNames={"$ref":"#/$defs/action"}` | 否
`pack.keys.styles.*` | `见定义 style` | 否
`pack.background(1)` | `对象` | 否
`pack.background(1).type` | `const="solid"` | 是
`pack.background(1).feedback` | `见定义 feedback` | 否
`pack.background(1).id` | `enum=["cube4","solid4","solid6","solid8","solid12","solid20"]` | 是
`pack.background(2)` | `对象` | 否
`pack.background(2).type` | `const="image"` | 是
`pack.background(2).feedback` | `见定义 feedback` | 否
`pack.background(2).src` | `见定义 image` | 是
`pack.background(3)` | `对象` | 否
`pack.background(3).type` | `const="video"` | 是
`pack.background(3).feedback` | `见定义 feedback` | 否
`pack.background(3).src` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]mp4$"` | 是
`pack.background(4)` | `对象` | 否
`pack.background(4).type` | `const="canvas"` | 是
`pack.background(4).src` | `见定义 image` | 否
`pack.background(4).html` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]html$"` | 是
`pack.background(4).css` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]css$"` | 是
`pack.background(4).js` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]js$"` | 是
`pack.background(5)` | `对象 · dependentRequired={"assetKind":["paletteHost"],"assetPath":["paletteHost"]}` | 否
`pack.background(5).type` | `const="html"` | 是
`pack.background(5).src` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]html$"` | 是
`pack.background(5).base` | `见定义 color` | 是
`pack.background(5).accent` | `见定义 color` | 是
`pack.background(5).paletteHost` | `字符串 · pattern="^(?=.{1,253}$)(?!(?:.*[.])(?:localhost\|local\|internal\|lan\|home\|arpa\|onion)$)(?:(?!xn--)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?[.])+[a-z]{2,63}$"` | 否
`pack.background(5).assetKind` | `enum=["color","theme","image"]` | 否
`pack.background(5).assetPath` | `字符串 · pattern="^/(?:[a-z0-9_-]{1,32}/){0,3}[a-z0-9_-]{1,40}[.](json\|png\|txt)$"` | 否
`pack.background(6)` | `对象` | 否
`pack.background(6).type` | `const="studio"` | 是
`pack.background(6).src` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]html$"` | 是
`pack.background(6).base` | `见定义 color` | 是
`pack.layout(1)` | `对象` | 否
`pack.layout(1).preset` | `enum=["nine","qwerty"]` | 是
`pack.layout(2)` | `对象` | 否
`pack.layout(2).rows` | `数组 · minItems=1 · maxItems=7` | 是
`pack.layout(2).rows[]` | `见定义 row` | 否
`pack.pages` | `对象 · minProperties=1` | 否
`pack.pages.full(1)` | `对象` | 否
`pack.pages.full(1).preset` | `enum=["nine","qwerty"]` | 是
`pack.pages.full(2)` | `对象` | 否
`pack.pages.full(2).rows` | `数组 · minItems=1 · maxItems=7` | 是
`pack.pages.full(2).rows[]` | `见定义 row` | 否
`pack.pages.minimal9(1)` | `对象` | 否
`pack.pages.minimal9(1).preset` | `enum=["nine"]` | 是
`pack.pages.minimal9(2)` | `对象` | 否
`pack.pages.minimal9(2).rows` | `数组 · minItems=1 · maxItems=7` | 是
`pack.pages.minimal9(2).rows[]` | `见定义 row` | 否
`pack.pages.minimal26(1)` | `对象` | 否
`pack.pages.minimal26(1).preset` | `enum=["qwerty"]` | 是
`pack.pages.minimal26(2)` | `对象` | 否
`pack.pages.minimal26(2).rows` | `数组 · minItems=1 · maxItems=7` | 是
`pack.pages.minimal26(2).rows[]` | `见定义 row` | 否
`pack.pages.numbers(1)` | `对象` | 否
`pack.pages.numbers(1).preset` | `enum=["numbers"]` | 是
`pack.pages.numbers(2)` | `对象` | 否
`pack.pages.numbers(2).rows` | `数组 · minItems=1 · maxItems=7` | 是
`pack.pages.numbers(2).rows[]` | `见定义 numericRow` | 否
`pack.pattern` | `对象` | 否
`pack.pattern.marks` | `对象 · propertyNames={"$ref":"#/$defs/action"}` | 否
`pack.pattern.marks.*` | `enum=["★","☆","♥","◆","●","▲","✦","☀","☁","♫","✓","✿"]` | 否
`pack.pattern.pressedMarks` | `对象 · propertyNames={"$ref":"#/$defs/action"}` | 否
`pack.pattern.pressedMarks.*` | `enum=["★","☆","♥","◆","●","▲","✦","☀","☁","♫","✓","✿"]` | 否
`pack.pattern.icons` | `对象 · propertyNames={"$ref":"#/$defs/action"}` | 否
`pack.pattern.icons.*` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]png$"` | 否
`pack.pattern.tint` | `见定义 color` | 否
`pack.pattern(1).marks` | `minProperties=1` | 是
`pack.pattern(2).pressedMarks` | `minProperties=1` | 是
`pack.pattern(3).icons` | `minProperties=1` | 是
`pack.keyHtml` | `对象` | 否
`pack.keyHtml.src` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]html$"` | 是
`pack.keyHtml.ink` | `见定义 color` | 是
`pack.keyHtml.pressedInk` | `见定义 color` | 是
`pack.keyHtml.panel` | `enum=["full","numbers","minimal26","minimal9"]` | 否
`pack.keyHtml.engine` | `const="studio"` | 否
`pack.themes` | `数组 · minItems=1 · maxItems=16` | 否
`pack.themes[]` | `对象` | 否
`pack.themes[].name` | `字符串 · pattern="^[一-鿿A-Za-z0-9_-]{1,24}$"` | 是
`pack.themes[].day` | `数组 · minItems=9 · maxItems=9` | 是
`pack.themes[].day[]` | `见定义 color` | 否
`pack.themes[].night` | `数组 · minItems=9 · maxItems=9` | 否
`pack.themes[].night[]` | `见定义 color` | 否
`pack.defaultTheme` | `字符串 · pattern="^[一-鿿A-Za-z0-9_-]{1,24}$"` | 否
`pack.effect` | `字符串 · enum=["rise","wave"]` | 否
`pack.controls` | `数组 · minItems=1 · maxItems=16` | 否
`pack.controls[]` | `对象` | 否
`pack.controls[].id` | `字符串 · pattern="^[a-z][a-z0-9_]{0,23}$"` | 是
`pack.controls[].label` | `字符串 · pattern="^.{1,32}$"` | 是
`pack.controls[].help` | `字符串 · pattern="^.{0,100}$"` | 否
`pack.controls[].visibleIf` | `字符串 · pattern="^[a-z][a-z0-9_]{0,23}$"` | 否
`pack.controls[].type` | `enum=["switch","enum","slider","color"]` | 是
`pack.controls[].min` | `整数 · minimum=0 · maximum=10000` | 否
`pack.controls[].max` | `整数 · minimum=0 · maximum=10000` | 否
`pack.controls[].step` | `整数 · minimum=0 · maximum=10000` | 否
`pack.controls[].choices` | `数组 · minItems=2 · maxItems=16` | 否
`pack.controls[].choices[]` | `字符串 · pattern="^.{1,24}$"` | 否
`pack.controls[].default` | `整数 · minimum=0 · maximum=10000` | 是
`pack.wheel` | `对象` | 否
`pack.wheel.candidate_wheel` | `布尔` | 否
`pack.wheel.symbol_wheel` | `布尔` | 否
`pack.wheel.glass_wheel` | `布尔` | 否
`pack.wheel.wheel_scale` | `整数 · minimum=70 · maximum=150` | 否
`pack.wheel.wheel_dx` | `整数 · minimum=-60 · maximum=60` | 否
`pack.wheel.wheel_dy` | `整数 · minimum=-100 · maximum=100` | 否
`pack.wheel.wheel_travel` | `整数 · minimum=20 · maximum=100` | 否
`pack.wheel.wheel_alpha` | `整数 · minimum=40 · maximum=100` | 否
`pack.wheel.wheel_gap` | `整数 · minimum=0 · maximum=8` | 否
`pack.wheel.wheel_line` | `整数 · minimum=0 · maximum=4` | 否
`pack.wheel.wheel_bg` | `整数 · minimum=-2147483648 · maximum=2147483647` | 否
`pack.wheel.wheel_fg` | `整数 · minimum=-2147483648 · maximum=2147483647` | 否
`pack.wheel.wheel_highlight` | `整数 · minimum=-2147483648 · maximum=2147483647` | 否
`pack.wheel.word_wheel` | `字符串 · pattern="^((Raise\|Pin\|Pick\|Lower\|Forget\|Reset)(,(Raise\|Pin\|Pick\|Lower\|Forget\|Reset))*)?$"` | 否
`pack.appearance` | `对象` | 否
`pack.appearance.key_bare` | `布尔` | 否
`pack.appearance.key_border` | `布尔` | 否
`pack.appearance.key_bold` | `布尔` | 否
`pack.appearance.inverse_keys` | `布尔` | 否
`pack.appearance.liquid` | `布尔` | 否
`pack.appearance.glass_menu` | `布尔` | 否
`pack.appearance.glass_sentence` | `布尔` | 否
`pack.appearance.glass_code` | `布尔` | 否
`pack.appearance.glow` | `布尔` | 否
`pack.appearance.height` | `整数 · minimum=180 · maximum=340` | 否
`pack.appearance.keyboard_top` | `整数 · minimum=0 · maximum=40` | 否
`pack.appearance.keyboard_bottom` | `整数 · minimum=0 · maximum=60` | 否
`pack.appearance.candidate_top` | `整数 · minimum=0 · maximum=16` | 否
`pack.appearance.candidate_bottom` | `整数 · minimum=0 · maximum=16` | 否
`pack.appearance.radius` | `整数 · minimum=0 · maximum=40` | 否
`pack.appearance.glass` | `整数 · minimum=15 · maximum=85` | 否
`pack.appearance.key_opacity` | `整数 · minimum=0 · maximum=100` | 否
`pack.appearance.gradient` | `整数 · minimum=0 · maximum=100` | 否
`pack.appearance.night/key_opacity` | `整数 · minimum=0 · maximum=100` | 否
`pack.appearance.night/gradient` | `整数 · minimum=0 · maximum=100` | 否
`feedback` | `对象` | 否
`feedback.js` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]js$"` | 是
`feedback.accent` | `见定义 color` | 是
`image` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.](jpg\|png)$"` | 否
`color` | `字符串 · pattern="^#[a-fA-F0-9]{6}$"` | 否
`action` | `字符串 · pattern="^([a-z0-9.,!?@_*/=+-]\|letters:(abc\|def\|ghi\|jkl\|mno\|pqrs\|tuv\|wxyz)\|⌫\|⇧\|↵\| \|123\|符号\|language\|分词\|锁定\|，\|。\|Spacer)$"` | 否
`row` | `对象` | 否
`row.inset` | `数 · minimum=0 · maximum=3` | 否
`row.weight` | `数 · minimum=0.5 · maximum=3` | 否
`row.keys` | `数组 · minItems=1 · maxItems=14` | 是
`row.keys[](1)` | `见定义 action` | 否
`row.keys[](2)` | `见定义 key` | 否
`key` | `对象` | 否
`key.tap` | `见定义 action` | 是
`key.up` | `见定义 action` | 否
`key.down` | `见定义 action` | 否
`key.hold` | `见定义 action` | 否
`key.width` | `数 · minimum=0.5 · maximum=8` | 否
`key.before` | `数 · minimum=0 · maximum=4` | 否
`key.wheel` | `数组 · minItems=2 · maxItems=16` | 否
`key.wheel[]` | `见定义 action` | 否
`numericRow` | `对象` | 否
`numericRow.inset` | `数 · minimum=0 · maximum=3` | 否
`numericRow.weight` | `数 · minimum=0.5 · maximum=3` | 否
`numericRow.keys` | `数组 · minItems=1 · maxItems=14` | 是
`numericRow.keys[](1)` | `见定义 action` | 否
`numericRow.keys[](2)` | `见定义 numericKey` | 否
`numericRow.keys[](3)` | `const="ABC"` | 否
`numericKey` | `对象` | 否
`numericKey.tap(1)` | `const="ABC"` | 是
`numericKey.tap(2)` | `见定义 action` | 是
`numericKey.up` | `见定义 action` | 否
`numericKey.down` | `见定义 action` | 否
`numericKey.hold` | `见定义 action` | 否
`numericKey.width` | `数 · minimum=0.5 · maximum=8` | 否
`numericKey.before` | `数 · minimum=0 · maximum=4` | 否
`numericKey.wheel` | `数组 · minItems=2 · maxItems=16` | 否
`numericKey.wheel[]` | `见定义 action` | 否
`style` | `对象` | 否
`style.face` | `见定义 color` | 是
`style.pressed` | `见定义 color` | 是
`style.ink` | `见定义 color` | 是
`style.radius` | `整数 · minimum=0 · maximum=24` | 是
`style.pressedInk` | `见定义 color` | 否

### [API 1](pack.schema.json)

字段路径 | 类型和约束 | 在父项中必填
---|---|---
`pack` | `对象` | 是
`pack.api` | `const=1` | 是
`pack.id` | `字符串 · pattern="^[a-z][a-z0-9_-]{0,39}$"` | 是
`pack.version` | `整数 · minimum=1 · maximum=999999999` | 是
`pack.layout(1)` | `对象` | 否
`pack.layout(1).preset` | `enum=["qwerty","nine"]` | 是
`pack.layout(2)` | `对象` | 否
`pack.layout(2).rows` | `数组 · minItems=1 · maxItems=7` | 是
`pack.layout(2).rows[]` | `见定义 row` | 否
`pack.keys` | `对象` | 否
`pack.keys.face` | `见定义 color` | 是
`pack.keys.pressed` | `见定义 color` | 是
`pack.keys.ink` | `见定义 color` | 是
`pack.keys.radius` | `整数 · minimum=0 · maximum=24` | 是
`pack.keys.icons` | `对象 · propertyNames={"$ref":"#/$defs/action"}` | 否
`pack.keys.icons.*` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]png$"` | 否
`pack.keys.marks` | `对象 · propertyNames={"$ref":"#/$defs/action"}` | 否
`pack.keys.marks.*` | `enum=["★","☆","♥","◆","●","▲","✦","☀","☁","♫","✓","✿"]` | 否
`pack.background(1)` | `对象` | 否
`pack.background(1).type` | `const="solid"` | 是
`pack.background(1).feedback` | `见定义 feedback` | 否
`pack.background(1).id` | `enum=["cube4","solid4","solid6","solid8","solid12","solid20"]` | 是
`pack.background(2)` | `对象` | 否
`pack.background(2).type` | `const="image"` | 是
`pack.background(2).feedback` | `见定义 feedback` | 否
`pack.background(2).src` | `见定义 image` | 是
`pack.background(3)` | `对象` | 否
`pack.background(3).type` | `const="video"` | 是
`pack.background(3).feedback` | `见定义 feedback` | 否
`pack.background(3).src` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]mp4$"` | 是
`pack.background(4)` | `对象` | 否
`pack.background(4).type` | `const="canvas"` | 是
`pack.background(4).src` | `见定义 image` | 否
`pack.background(4).html` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]html$"` | 是
`pack.background(4).css` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]css$"` | 是
`pack.background(4).js` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]js$"` | 是
`feedback` | `对象` | 否
`feedback.js` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.]js$"` | 是
`feedback.accent` | `见定义 color` | 是
`image` | `字符串 · pattern="^[a-z0-9][a-z0-9_-]{0,47}[.](jpg\|png)$"` | 否
`color` | `字符串 · pattern="^#[a-fA-F0-9]{6}$"` | 否
`action` | `字符串 · pattern="^([a-z0-9.,!?@_+-]\|letters:(abc\|def\|ghi\|jkl\|mno\|pqrs\|tuv\|wxyz)\|⌫\|⇧\|↵\| \|123\|符号\|language\|分词\|锁定\|，\|。\|Spacer)$"` | 否
`row` | `对象` | 否
`row.inset` | `数 · minimum=0 · maximum=3` | 否
`row.weight` | `数 · minimum=0.5 · maximum=3` | 否
`row.keys` | `数组 · minItems=1 · maxItems=14` | 是
`row.keys[](1)` | `见定义 action` | 否
`row.keys[](2)` | `见定义 key` | 否
`key` | `对象` | 否
`key.tap` | `见定义 action` | 是
`key.up` | `见定义 action` | 否
`key.down` | `见定义 action` | 否
`key.hold` | `见定义 action` | 否
`key.width` | `数 · minimum=0.5 · maximum=8` | 否
`key.before` | `数 · minimum=0 · maximum=4` | 否
