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
