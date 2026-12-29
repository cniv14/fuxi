# 浅海 · PolarUI 1

在主题页导入 [tidepanel.zip](collection/tidepanel.zip)，选择主题 → 配置 → 通用媒体 → H5 外观接管。预览使用真实网页和三行虚拟几何，首帧就绪后确认，北极狐还需保存。重新展开键盘。关掉同一开关恢复扩展模式，也可以选择系统主题。北极狐首页另有恢复按钮。947 的设置首页在下次创建时将外观行改指北极狐；不移除原 Activity，不修改宿主配置。

[源码](examples/tidepanel/panel1.html) 使用 API 2 的 media.version=1，base 保留名 panel1.html。仅这个位置、完整 SHA-256 匹配 PolarPanel 才会运行 JS。改动后须审查 HTML 和运行库、同步双端摘要及测试，未匹配仅保存。授权仅存在本机。Android 8+。整页接管限定为键区底板和键帽底图，模板不使用通用透明度；不替换工具栏、候选、原生字形、触控、无障碍和手势。伏羲已有整页位图优先，编辑和搜索不接管；北极狐限定 947 n01，原有上层装饰可叠加。密码等敏感字段禁用接管。超时或渲染进程退出恢复原生绘制。

* PolarUI.version、capabilities() 和 subscribe((type,data)=>...)，订阅返回取消函数。layout 为 {w,h,boxes}，每项 [x,y,width,height]，仅物理几何。visibility 为文档可见布尔值。action('tint','#42dacc') 修改局部高光，其他动作返回 {error:'UNSUPPORTED'}。没有输入、候选、命令、联网、设置写入或通用原生桥。
* PolarLive2D.load(canvas, moc3Base64, pngDataURL) 使用本地 WebGL。仅小型 Cubism 3 v1 单个无蒙版网格、单轴线性形变，须自备获授权模型和贴图并随模板审核。返回 setParameter(v)、setExpression(v)（同一轴数值，范围 ±1）、playMotion(target,ms)（线性过渡）、transform(xPercent,yPercent,scale)、resize(w,h)、hide/show、pause/resume。没有 motion3、表情文件、物理或完整 SDK。示例不包含角色模型。旧北极狐分层页仍可使用 PolarLive2D.open。
