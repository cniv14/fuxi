# 浅海 · PolarUI 1

在主题页导入 [tidepanel.zip](collection/tidepanel.zip)，选择主题 → 配置 → 通用媒体 → H5 外观接管。预览使用真实网页和三行虚拟几何，首帧就绪后确认，北极狐还需保存。重新展开键盘。关掉同一开关恢复扩展模式，也可以选择系统主题。北极狐首页另有恢复按钮。947 的设置首页在下次创建时将外观行改指北极狐；不移除原 Activity，不修改宿主配置。

[源码](examples/tidepanel/panel1.html) 使用 API 2 的 media.version=1，base 保留名 panel1.html。仅这个位置、完整 SHA-256 匹配 PolarPanel 才会运行 JS。改动后须审查 HTML 和运行库、同步双端摘要及测试，未匹配仅保存。授权仅存在本机。Android 8+。整页接管限定为键区底板和键帽底图，模板不使用通用透明度；不替换工具栏、候选、原生字形、触控、无障碍和手势。伏羲已有整页位图优先，编辑和搜索不接管；北极狐限定 947 n01，原有上层装饰可叠加。密码等敏感字段禁用接管。超时或渲染进程退出恢复原生绘制。

* PolarUI.version、capabilities() 和 subscribe((type,data)=>...)，订阅返回取消函数。layout 为 {w,h,boxes}，每项 [x,y,width,height]，仅物理几何。visibility 为文档可见布尔值。action('tint','#42dacc') 修改局部高光，其他动作返回 {error:'UNSUPPORTED'}。没有输入、候选、命令、联网、设置写入或通用原生桥。
* PolarLive2D.load(canvas, moc3Base64, pngDataURL) 使用本地 WebGL。仅小型 Cubism 3 v1 单个无蒙版网格、单轴线性形变，须自备获授权模型和贴图并随模板审核。返回 setParameter(v)、setExpression(v)（同一轴数值，范围 ±1）、playMotion(target,ms)（线性过渡）、transform(xPercent,yPercent,scale)、resize(w,h)、hide/show、pause/resume。没有 motion3、表情文件、物理或完整 SDK。示例不包含角色模型。旧北极狐分层页仍可使用 PolarLive2D.open。

## PolarUI 2 · 鸢尾

[导入鸢尾 ZIP](collection/irisdeck.zip) → 选择主题 → 配置 → H5 外观接管。伏羲可选择预览页，使用与键盘相同的 KeyboardGrid 排版，展示静态键名；北极狐预览为虚拟格，实用时匹配宿主。升级旧版本后请重新确认，授权与页面完整 SHA-256 绑定。

[HTML 源码](examples/irisdeck/panel2.html) 保持至 `// AUTHOR` 换行结束的部分逐字节不变，尾部保留换行和 `</script>`。允许自己编写 1–24 行下列 JS 调用，UTF-8、LF、无缩进或空行：

```js
PolarUI.action("deck","#324577");
PolarUI.style("north","#bceefa",12);
PolarUI.style("wide","#aaddff",20);
```

deck 修改底板，style 依次匹配 all、north（顶部 22%）、middle、south（下缘超过 85%）、edge、wide（大于中位宽度 1.35 倍）、night。后写覆盖先写，圆角整数 0–24。layout 消息新增 night。visibility 和 subscribe 保留，v2 以 deck 替换 tint。越界参数、额外表达式、改动运行库、外链或任意脚本拒绝运行。没有向第三方开放通用 JS 解释器或实时按键流。

[布局定义](examples/irisdeck/pack.json) 采用伏羲 pages，full、minimal26、minimal9、numbers 四页，行数 1–7，每行 1–14 键，weight 0.5–3、inset 0–3，键 width 0.5–8、before 0–4。tap/up/down/hold 和 wheel（2–16 项）经 ResourcePacks.action 校验，再由真实手势操作。示例顶行上滑数字、逗号轮盘、宽空格。原生候选、工具栏与弹层不传给 JS。北极狐保存含 pages 的原包，使用 947 实际布局，管理中取回原包，不导入伏羲引擎动作。两端均不提供代码提交文本或读取编辑器的 API。

### 本地单网格角色

自备有权使用的 MOC3 v1 小模型与对应 PNG。运行 `python3 iris-model.py own.moc3 texture.png own.zip`，导入新 ZIP 并预览。脚本只检查头、尺寸及预算，不承诺模型兼容。新模板允许在 AUTHOR 区写一次 `PolarUI.model("模型Base64","PNGBase64");` 及其后一次 `PolarUI.motion(0.8,1200);`。不含 data URI 前缀。整页含资源最多 32768 字节，PNG 最长边 1024，建议小于 256。运行时验证索引、关键帧和顶点范围。模型用独立低透明度画布，在右上角播放一次，不监听触摸；失败时保留键盘。没有附带角色、SDK 或真实模型测试结果。离线测试 `node irisdeck-test.cjs` 用合成缓冲和模拟 WebGL 校验插值及错误处理。

### 原生区域与命令边界

在新版鸢尾 AUTHOR 区可以另写一行 `// toolbar=theme,Layouts,language,Emoji,Edit`。这行由伏羲直接解析，仅在接管首帧就绪、允许个性化且常规工具栏可见时应用。允许 1–6 项，取值 theme、Layouts、language、Emoji、Edit、width、punct，自动去重并保留输入法选择、设置、收起。每个入口由原生按钮展示和处理，网页不能代点。候选区通过 pack.json 的 appearance.candidate_top 和 candidate_bottom（0–16）控制留白，文字和点选始终由原生处理。947 不替换工具栏和候选控件。

| 接口 | 伏羲 | 北极狐 947 |
|---|---|---|
| PolarUI.layout / visibility | 只发送矩形、大小、夜间状态和文档可见性 | 同左，几何来自 n01 |
| 触摸、候选内容、光标、剪贴板、编辑器命令 | 不提供给接管网页 | 不提供给接管网页 |
| pages、wheel 按键弹层、工具栏 | 原生映射 | 仅保存原包 |
| 旧版独立动效事件 | 不映射 | 保留原权限，不转发给接管模板 |
| 未知接口、未审核页面、其他宿主版本 | 不执行未知调用 | 不接管 |

### Glass 34.7 兼容范围

原伏羲 pack.json API 1 仍可导入，首次写回配置时将 layout 转到 pages.full。API 2 也能直接接受 layout 和其他模式页，但不能同时指定 pages.full。旧画布规则、图案、键位和本地资源沿用原校验。北极狐宿主内的 wallpaper.json 是另一种包格式，不可直接作为伏羲 pack.json 安装。

panel2 的模型模板（冰湖）允许在 AUTHOR 段添加以下一行，不用登记每个作品的摘要。只允许固定事件和六位颜色参数。保留模板完整性校验，无任意脚本执行权。

    Polar.on("beat",()=>PolarUI.action("deck","#275482"));

Polar.api 为 1。Polar.on 返回取消函数。设置为只读空对象，ready 提供 preview 和 layer，resize 为 Android 像素宽高，layout 为 landscape，theme 为 dark，visibility 为 visible。以上事件和 settings 都可替代示例中的 beat。beat 只在单独开启离线节奏反馈后提供空对象，最快每 100 毫秒一次。脚本不能查询键名、位置或候选内容。原生负责按键和输入。通用键区不提供旧宿主的 key、touch、caps、gesture 或任意 JS。

伏羲 HTML 背景的手动 HTTPS 资源开关与交互互斥。开启交互会撤销该背景的联网和缓存，开启网络会关闭交互。关闭网络不会自动恢复交互。导入不会授权网络。资源请求只能由设置页手动发起，脚本不能请求。
