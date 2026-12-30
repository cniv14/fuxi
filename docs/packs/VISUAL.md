# API 2 网页权限、联网配色与 H5 键面

[主题指南](INTERFACE.md) 介绍整包选择、配色、组件管理和无需预登记的 Studio 离线脚本。本文的网页审核要求适用于 WebView。

## 整页面板快速入口

[Lagoon 整页模板](examples/lagoon/lagoon.html) 和 [示例清单](examples/lagoon/pack.json) 演示极简 26 键。运行 `python3 -B tools/fuxi/pack.py pack docs/packs/examples/lagoon lagoon.zip`，导入后在该版本的「网页权限与联网」中授权生成 H5 键面，选择「H5键面」组件，切换到极简 26 键。预览可在设置内查看静态效果。

```json
{"api":2,"id":"lagoon","version":1,"keyHtml":{"src":"lagoon.html","panel":"minimal26","ink":"#10374B","pressedInk":"#FFFDF7"}}
```

panel 可选 full、minimal9、minimal26 或 numbers。单包指定一个目标。要适配自己的布局，请在同包 pages 下写入对应目标并在导入后选择该页面。没有对应页时使用内置预设。设置页在 960×400 坐标系中调用原生 KeyPage.slots，跳过 Spacer，只把 [左,上,宽,高,静态标签] 数组传给已审核的 window.fxPanel。标签仅允许单个小写拉丁字母、数字，其他为空字符串。不读取用户编辑器布局、按键说明、当前输入、方案名或候选。示例在整页画布上绘制连贯背景、键形和小标签，返回 960×400 PNG 的 Base64，编码上限 524288 字符。

模板只在设置中离线预渲染，随后销毁网页。输入时原生层比对目标和规范化几何、静态标签，匹配才铺设整页底图。原生标签、按下反馈、触摸、手势、无障碍、输入动作及候选栏仍由伏羲控制。其他页面、布局不匹配、受保护输入框或生成失败时保留原生键面。网页不会获知实际按键或按下位置。原生底图适配宽高比时可能拉伸。面板不参与背景的实时事件通道。组合导出不带生成缓存，若导出的页面组合变化，需在新包上重新生成。

## 安装、授权与撤销

在「主题 → 导入主题」导入 ZIP。选择背景、H5 键面和本地组件的操作不会授予权限。在「编辑 → 添加布局与组件 → 已安装的主题」选择版本，再点「网页权限与联网」，查看包名、版本、SHA-256 内容指纹和声明的域名。审核网页背景和 WebView 键面生成需要 Android 11 的内容捕获保护。Android 10 仍可撤销旧权限，支持 JavaScriptSandbox 的设备可使用独立的设置页离线生成。

| 权限 | 默认 | 范围 |
| --- | --- | --- |
| 本地运行 | 关闭 | 审核过的背景页面，开启后默认纯外观 |
| 交互反馈 | 关闭 | 须先启用背景。仅有抽象按下、松开和候选栏显示状态 |
| 手动获取网络资源 | 关闭 | 须先启用背景，并在清单声明唯一 HTTPS 主机。授权后仍需点击对应的「立即获取」按钮 |
| 生成 H5 键面 | 关闭 | 明确确认后，仅在设置中离线运行一次审核过的键面模板，保存两种键帽状态或整页面板底图 |

再次点击对应按钮撤销。撤销运行会同时清除交互、联网和资源缓存。撤销联网清除缓存，不能撤回已经发出的请求。撤销键面会清除底图。重新打开键盘应用更改。授权绑定包 id、版本、策略版本、所有文件名、文件长度与原始字节。改动任何文件或域名均需重新授权，删除和重新安装也会清除原授权。旧全局 H5 开关不再生效。组合导出只带清单和来源素材，不带用户授权、远程颜色或生成的底图。导出的包仍可能声明域名，接收者须自行确认。

## 纯外观和交互

纯外观网页只收到 show、hide、theme 以及浏览器自身 resize，不能接收按下、松开、候选状态、键码、坐标、输入文本、候选词、剪贴板、账户或编辑器信息。显示和隐藏本身仍可能反映键盘使用时间。开启交互后网页可以感知按键时序，存在推测打字节奏的风险。按下事件节流为 75 ms，同时过滤对应的松开或取消。隐藏页面或撤销交互会清除按压状态。所有输入由原生组件处理。密码、隐私模式及受保护输入框不使用这些网页背景或 H5 键面。原生声明式画布的局部触摸效果不执行网页代码，也没有网络接口。

背景随窗口和父容器的可见性暂停或恢复，隐藏时清除未配对的按压状态。WebView 始终禁网。使用无基址 data: 页面、限制性 CSP，拦截资源请求、导航、窗口、下载、文件、权限和存储。没有原生 JS 操作桥。始终只接受维护者审核的精确页面字节。系统 WebView 并非独立无权限应用，仍依赖平台正确性，无法保证对不可信脚本的通用隔离。只安装信任来源的包。

## 授权 HTTPS 资源

兼容字段 paletteHost 指定唯一服务器，assetKind 选择固定路径与类型。省略 assetKind 保持原配色协议。每个网页背景只声明一种网络素材。用户必须开启本地运行、单独允许联网并主动点击获取。联网单独授权、默认关闭；与网页交互反馈互斥。开启交互会撤销联网并删除缓存，开启联网会关闭交互。关闭其中一项不会自动恢复另一项。接收的资源仅在原生层叠加于对应 H5 背景，不用于键面、输入或脚本。撤销即删除本地授权缓存，失败不替换原有数据。

| assetKind | HTTPS GET 路径 | MIME | 正文上限 |
| --- | --- | --- | --- |
| color | /.well-known/fuxi-color.txt | text/plain | 7 字节 |
| theme | /.well-known/fuxi-theme.json | application/json | 1024 字节 |
| image | /.well-known/fuxi-texture.png | image/png | 131072 字节 |

[主题请求清单](fixtures/theme.json) 和 [图片请求清单](fixtures/image.json) 需要与原始 tide.html 放在同目录，将清单重命名为 pack.json。示例主机使用保留的 .invalid，不会提供真实服务。发布时请替换为自己控制的合规域名。默认路径见上表。可用 assetPath 声明受限的固定路径，详见主题指南。禁止查询参数和上传请求。

[主题 JSON 示例](fixtures/theme-response.json) 恰好包含 start、end 两个 #RRGGBB 字符串、axis（vertical、horizontal 或 diagonal）和 opacity（5 到 45 的整数百分比）。只缓存规范化后四个字段。PNG 仅接受宽高各 1–512 像素的 8 位 RGB/RGBA、非隔行、无附加块静态图，最多 64 块，检查长度、CRC 和解码结果。原生透明度固定 88/255。导出时建议关闭元数据和颜色描述文件。服务器应提供明确 Content-Length，文本类型可带 ; charset=utf-8，PNG 不带参数。

### 旧版纯色协议

在 tide 的 background 内增加 `"paletteHost":"colors.example.invalid"`。仅支持一个小写 ASCII 域名，不填协议、路径、端口、IP、用户信息或查询参数。参考 [测试清单](fixtures/palette.json) 与 [模拟响应](fixtures/response.json)。示例域名保留用于测试，不提供真实服务。实际使用需改为自己控制且配有有效证书的域名。

设置页的手动刷新仅发送固定路径的无凭据 GET。开启权限、导入、预览、输入和网页事件均不会自动请求。DNS、IP、请求时间和 TLS 网络特征可能向解析服务或目标服务器暴露，并可能用于关联身份。请求不包含输入、设备标识、包名、Cookie、Referer 或用户令牌。网络响应由原生层处理，不传入 JS，不允许远程脚本、HTML 或任意 API。

```http
GET /.well-known/fuxi-color.txt HTTP/1.1
Host: colors.example.invalid
Accept: text/plain
Connection: close
```

只用经检查的公网 IPv4 结果连接 443，TLS 按声明主机验证服务身份，拒绝本地、私网和保留地址、重定向与多余的响应格式。对于 color，须返回 HTTP/1.1 或 1.0 的 200、Content-Type 为 text/plain 或 text/plain; charset=utf-8、Content-Length 为 7。正文严格为 #RRGGBB 七个 ASCII 字节，不加换行。头部不超过 8 KiB。不支持分块传输、压缩、Set-Cookie 或重复响应头。成功后原生层给该网页背景覆盖一层低透明度色彩。失败保留先前颜色，撤销联网可恢复原色。

## H5 键面

```sh
python3 -B tools/fuxi/pack.py pack docs/packs/examples/jade jade.zip
```

导入后点「网页权限与联网 → 授权生成 H5 键面」，成功后选择「H5键面」。可与其他包的布局、图案、背景分别搭配。见 [jade.html](examples/jade/jade.html)。

```json
{"api":2,"id":"jade","version":1,
 "keyHtml":{"src":"jade.html","ink":"#103F3B","pressedInk":"#F6FFFE"}}
```

HTML、CSS 和 JS 在设置中生成一个 192×96 的 PNG，左右两个 96×96 格分别为普通、按下状态。固定读取 window.fxAtlas 的 PNG Base64 字符串，限制长度、MIME 和像素尺寸，随后销毁网页。没有授权、超时、模板错误或解码失败时回退到原生键帽。输入时仅由原生层在当前矩形内缩放底图、选择状态、绘制文字、图标和装饰。H5 底图和 ink 优先于普通键帽配色。原生布局 pages 决定几何，网页不接收真实键位、页面、手势或候选。对于整页预渲染，请参阅本文顶部的 Lagoon 示例。输入时不在按键上运行 JS。

模板角色分别审核，背景 tide、双状态键面 jade 和整页 lagoon 不能互换。提交新模板请按 [审核流程](CREATOR.md) 提交完整源码、用途、资源上限和测试结果。资源包不能自行扩充审核清单。

## 验证

运行 `python3 -B tools/fuxi/test_visual.py -v`、`node tools/fuxi/check_jade.js`、`node tools/fuxi/check_tide.js` 做本地格式、源码及模拟画布检查。它们没有执行 Android 网络栈或 WebView。设备验证还须覆盖首次拒绝、重装、撤销、升级、敏感字段、私网 DNS、TLS 证书失败、错误响应、渲染进程退出、屏幕旋转和两种模式下的原生触摸及无障碍操作。

手动刷新只接受点击时的那次联网授权。下载过程中撤销联网、本地运行或改用交互时，未完成的请求不能再写入缓存。重新授权后请再次点击获取。已发出的请求无法撤回。

### 通用媒体反馈的生效时机

重新打开键盘时加载已启用的网页和短音。已打开的键盘在触发反馈前复核当前主题和媒体开关。切换到其他主题、关闭短音或音量设为 0 后，下一次按键不再触发旧短音。已加载的短音按最新音量播放，已播放的片段不会被截断。关闭接管、撤销节奏授权或面板指纹变化后，旧面板不再收到新的 beat。开启新组件或从零音量首次加载音频仍需重新打开键盘。

在仓库根目录使用 JDK 17、Gradle 9.6.1 的 Kotlin 编译器离线复测反馈判断（仅 JVM，不模拟 Android 播放或 WebView）：

```bash
lib="$GRADLE_HOME/lib"
tmp=$(mktemp -d)
"$JAVA_HOME/bin/java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$lib/kotlin-stdlib-2.3.21.jar" app/src/main/java/cn/fuxi/input/fuxi/MediaFeedback.kt tools/fuxi/MediaFeedbackSmoke.kt -d "$tmp/test.jar"
"$JAVA_HOME/bin/java" -cp "$tmp/test.jar:$lib/kotlin-stdlib-2.3.21.jar" cn.fuxi.input.fuxi.MediaFeedbackSmokeKt
```
