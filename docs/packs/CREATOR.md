# 伏羲资源包创作指南

[主题指南](INTERFACE.md) 介绍整包选择、配色、组件管理和无需预登记的 Studio 离线脚本。本文的网页审核要求适用于 WebView。

## 从一个独立图案包开始

在仓库根目录使用 Python 3.9+。工具只使用标准库和仓库内置的两份 Schema，不联网，不运行包内代码。请把输出放在源目录外，输出路径必须尚不存在。

```sh
python3 -B tools/fuxi/pack.py validate docs/packs/examples/petals
python3 -B tools/fuxi/pack.py pack docs/packs/examples/petals petals.zip
python3 -B tools/fuxi/pack.py validate petals.zip
python3 -B tools/fuxi/pack.py pack docs/packs/examples/contrast contrast.zip
```

在「主题 → 导入主题」分别导入两个 ZIP，进入「编辑 → 添加布局与组件」，选 petals 的「图案」和 contrast 的「键帽」。重新打开键盘，按空格可看到花朵变成心形。按回车和退格可看到不同于普通键的配色。把「图案」改回「使用本机设置」即可恢复键帽包原有的装饰。预览展示所选包自身，跨包组合以实际键盘为准。

复制 [petals](examples/petals/pack.json) 目录改名，修改 id 和颜色后重新校验打包。工具按文件名排序、固定日期和权限、无压缩写入。输入文件字节相同时输出一致。validate 可读取目录或 ZIP，会检查结构、大小、路径、CRC、重复字段、页面必备按键、资源引用、动效和网页审核摘要。PNG 检查块 CRC 和尺寸，JPEG 与 MP4 只做基本结构检查。像素、视频时长、轨道和设备解码能力还需在 Android 验证。命令行返回非零表示校验失败。工具以仓库内可信 Schema 为准，不加载作者提供的 Schema。

## 按键、图案与状态

API 2 的 pattern 可以单独发布。marks 显示在左下角，pressedMarks 在按下或 Shift 锁定时替代对应 marks，icons 在右下角绘制 PNG，tint 为字符颜色。没有 tint 时使用当前键文字颜色。图案包整体优先于 keys 内嵌装饰，未指定的键不借用旧图案。图标只做装饰，不替换原键名、手势或辅助功能标签。

```json
{"api":2,"id":"garden","version":1,
 "pattern":{"marks":{" ":"✿"},"pressedMarks":{" ":"♥"},"tint":"#A92D59"}}
```

可添加 `"icons":{"a":"leaf.png","b":"leaf.png"}`，将对应 PNG 放在根目录。每个文件最多 64 KiB、每边最多 128 像素。多个键可共用同一图标。字符可选 ★ ☆ ♥ ◆ ● ▲ ✦ ☀ ☁ ♫ ✓ ✿。空白键 Spacer 不绘制装饰。每个图案包至少提供一种非空映射。

[contrast](examples/contrast/pack.json) 演示 keys.styles。选择器精确匹配主动作，跨页面同动作共用。每条样式独立提供 face、pressed、ink、radius，可加 pressedInk，默认为该条 ink。全局 keys 同样支持 pressedInk。颜色使用 #RRGGBB，radius 为 0–24 dp 整数，受实际键大小限制。现有裸键、玻璃和透明度设置仍会影响完整模式底色。自定义图片键保留原图。请检查浅色、深色和按压状态的清晰度。

## 布局与动作

每行 weight 为 0.5–3，整页按各行权重比例分高。每行宽度按 2 × inset 加各键 width 和 before 之和分配。inset 范围 0–3，before 范围 0–4，width 范围 0.5–8。每页 1–7 行，每行 1–14 键。默认 weight、width 为 1，inset、before 为 0。

tap 为主动作，可以简写成字符串。up、down、hold 分别为上滑、下滑和长按。极简模式使用原有点按与长按逻辑，不会自动开启滑动。主动作、手势和装饰选择器使用以下白名单。

- 小写 a–z、0–9，以及单字符 `. , ! ? @ _ + -`。
- `⌫`、`⇧`、`↵`、单个半角空格、`123`、`符号`、`language`、`分词`、`锁定`、`，`、`。`、`Spacer`。
- `letters:` 加 abc、def、ghi、jkl、mno、pqrs、tuv 或 wxyz。分组输入效果受当前输入方案影响。
- ABC 仅额外允许在数字页作为 tap 返回字母页。动作白名单不开放命令、任意文本、剪贴板或文件访问。

| 目标 | 对应入口 | 自定义页必备主动作 |
| --- | --- | --- |
| full | 完整模式字母页 | 空格、123、⌫、↵ |
| minimal26 | 极简 26 键 | 同上，加全部 26 个小写字母 |
| minimal9 | 极简九宫格 | 同上四个基础键，加八个 letters 分组 |
| numbers | 两种模式数字页 | 十个数字、ABC、⌫、↵ |

预设及示例见 [API 2](API2.md)。编辑页、工具栏和其他自定义屏幕保持原设置。对于窄屏，请自行减少同一行的键数。

## 背景和审核

图片、视频、四维背景可选 feedback。原生画布事件和范围见 [API 1](README.md)。原生触摸位置只在绘制器内部使用。网页只收到 [API 2 单向事件](API2.md) 中列出的布尔值和事件名。隐藏时暂停，结束输入时销毁，故障时回退原生画布。

提交新 H5 模板时，提供一份完整、可读且不混淆的 UTF-8 单文件 HTML、授权信息、预期截图、事件清单和资源上限。不得依赖外部素材、网络、设备权限、持久化、原生桥或用户输入。维护者需要审阅 CSP、脚本和生命周期，检查离线运行、拒绝导航、隐藏暂停、销毁、性能和敏感输入框，确认后才能通过应用源码更新 ReviewedWall.approved。任何字节变化都需重新审核。资源包本身不能授予执行权限。审核前可在独立浏览器中开发自己的页面，或发布开放的原生声明式动效。当前背景只允许 tide.html，键面只允许 jade.html 和 lagoon.html。详见 [分项授权、联网主题、PNG 纹理和 H5 整页面板](VISUAL.md)。

## 升级、导出和恢复

1. API 1 可继续使用。迁往 API 2 时将 layout 对象移动至 pages.full，保留 keys 和 background。想把内嵌装饰独立选择时，将 marks 和 icons 移入 pattern。旧客户端不了解新字段，请保留旧包供回退。
2. 保持 id 不变，递增 version。不同版本并存，重复版本拒绝覆盖。主题库导入会选用新版本，权限需重新确认。逐项启用并确认后再删除旧版本，删除只停用指向该版本的组件。
3. 导出组合会创建新的 API 2 包，包含已选包组件及引用素材。当前导入主题下编辑的字母与数字页可写入完整导出。未选择的组件、全局编辑器布局、词库、隐私设置及网页授权均不导出。已选组件损坏时先停用或重装。若组合超过 12 个文件或 32 MiB，请拆分导出。
4. 应用原备份与皮肤 ZIP 不包含组合包。请保留原 ZIP 和组合导出，换机后重新导入、选择和授权。卸载或清除数据会移除已安装包。使用常规单卷 ZIP，避免 ZIP64、加密文件、符号链接、嵌套目录和隐藏文件。

开发检查可运行 `python3 -B tools/fuxi/test_pack.py -v`，以及需要 jsonschema 的 `python3 -B tools/fuxi/check_packs.py -v` 和 `node tools/fuxi/check_tide.js`。前者在临时目录测试示例往返与异常 ZIP，不生成 Android 产物。
