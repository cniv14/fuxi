# Glass 组合资源包 API 2

[主题指南](INTERFACE.md) 介绍整包选择、配色、组件管理和无需预登记的 Studio 离线脚本。本文的网页审核要求适用于 WebView。

入口为「主题 → 导入主题」。导入后自动选用，权限另行确认，重新打开键盘生效。可以先点「预览此包」选择页面。未选择的页面继续使用原设置。旧包继续按 [API 1](README.md) 读取，文件、大小、CRC 和媒体限制不变。[API 2 Schema](pack2.schema.json) 用于校验字段，动作组合、文件完整性与 HTML 审核清单另由应用检查。

## 页面选择与导出

```json
{"api":2,"id":"split","version":1,"pages":{
  "full":{"preset":"qwerty"},
  "minimal9":{"preset":"nine"},
  "minimal26":{"preset":"qwerty"},
  "numbers":{"preset":"numbers"}
}}
```

API 2 用 pages 取代 layout。每个目标可从不同包选择，允许只发一个页面。keys、pattern、keyHtml 和 background 可单独发布。按键状态和图案优先级见 [创作指南](CREATOR.md)。full 使用原「布局」选择位，兼容 API 1。极简模式在键盘内切换九宫格或 26 键时重新应用对应页面。数字页在两种模式共享，编辑页、工具栏、其他自定义屏幕沿用原设置。在原生布局选择器选择布局或在编辑器保存后停用 full，其他目标可独立停用。

每个页面可用 rows 替代 preset，语法见 API 1。full 可选 qwerty 或 nine。minimal26 仅接受 qwerty 预设或包含所有小写英文字母的页。minimal9 仅接受 nine 预设或包含八个 letters: 分组的页。三类自定义字母页均须包含空格、⌫、↵ 和 123。极简键仍遵循原生点按和长按规则，不启用完整模式的滑动手势。numbers 自定义页须含 0 到 9、ABC、⌫ 和 ↵。请参考 [pages](examples/pages/pack.json)。

「另存主题 ZIP」把已启用的包页面、键帽、背景写入新包，每次生成新 id，version 为 1。只带实际引用的包内文件，按来源重命名以解决同名冲突。先重新校验，再向系统文件选择器指定的位置写入。单包总大小、文件数量限制仍然适用。当前导入主题下编辑过的字母与数字页可随包导出。未选择的默认页、全局编辑器私有布局、个人振动设置和 H5 授权不会导出。

## 实验性离线网页

详见 [按版本授权、联网主题、PNG 纹理和 H5 整页面板](VISUAL.md)。

```json
{"api":2,"id":"tide","version":1,"background":{
  "type":"html","src":"tide.html","base":"#132140","accent":"#6BE4FB"
}}
```

[潮汐示例](examples/tide/tide.html) 是单文件 HTML5 页面，内嵌 CSS、JavaScript 和 Canvas 2D。可离线单独打开。以下命令在仓库根目录制作两份示例，注意使用 LF 换行并保留页面原字节。

```sh
(cd docs/packs/examples/tide && zip -X ../tide.zip pack.json tide.html)
(cd docs/packs/examples/pages && zip -X ../pages.zip pack.json)
```

Android 11 及以上需在对应版本的「网页权限与联网」单独授权本地运行。默认纯外观，交互和手动联网分别确认。仅完整模式、允许动效的普通文本框和用户主动预览时可加载。旧系统、默认关闭、WebView 初始化失败、加载超时、进程退出或报告无响应时使用原生画布。base 和 accent 控制回退画布。更改开关后请重新打开键盘。

**WebView 信任边界**：只允许 ReviewedWall.approved 列出的完整页面 SHA-256，背景当前仅 tide.html，键面单独审核 jade.html 和 lagoon.html。即使只修改一个空格也会拒绝导入。非审核页面不会进入 WebView。清单随应用源码更新，资源包不能扩展白名单。新增模板需维护者审查整份页面、CSP、事件、资源与性能后在源码登记。公开摘要标识确切内容，不提供作者认证。不要将未知网页的摘要加入清单。可自由创作的动效继续使用 API 1 原生画布。

页面经审核后以无基址的 data: 不透明来源加载，不提供文件、内容 URI 或外部资源映射。CSP 默认拒绝资源，只有内置页面指定的内联样式和脚本可运行。禁止联网、导航、窗口、下载、文件选择、权限、定位、DOM 存储、数据库和第三方 Cookie。无原生 JS 接口，不改变全应用 Cookie 策略。此实现依赖系统 WebView 的安全性以及源码审核，没有独立的无网络权限应用进程，不能当成任意不可信脚本的通用沙箱。禁用 H5 即可只用原生动效。

## 单向接口

网页通过 `window.addEventListener("fx", ({detail}) => { /* 更新画面 */ })` 接收 JSON。无回传通道。只有启动时检查固定的 `window.fxReady===true` 布尔值。输入分发保留在原生键盘，页面不接收触摸、焦点、原始键码、位置、文本、候选词或编辑器对象。

| detail.type | 额外字段 | 时机 |
| --- | --- | --- |
| show / hide | 无 | 页面就绪、窗口显示或隐藏 |
| press / release | 无 | 仅授权交互后，首指按下和最终松开或取消，75 ms 内被过滤的按下不再发送对应松开，隐藏或撤销交互会清除按压状态 |
| compose | active 布尔值 | 仅授权交互后，合成候选栏显示状态变化及恢复 |
| theme | dark 布尔值 | 系统夜间模式，页面恢复和配置变化 |

页面自行监听 resize。示例画布上限 960×540，每帧至少间隔 40 ms，隐藏后取消绘制，结束输入或移除场景时销毁 WebView。页面能感知抽象交互时间，因此只允许审核模板。

## 检查

`python3 -B tools/fuxi/check_packs.py -v` 检查两版 Schema、示例、审核摘要、非法输入和源码接线。用 `node tools/fuxi/check_tide.js` 在模拟 Canvas 上执行示例脚本。两项都不能替代 Android 测试。设备上需验证导出重导、旋转、输入焦点、隐私字段、系统 WebView 不可用、进程终止、网络拦截、内存和帧率。
