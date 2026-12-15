# 伏羲输入法使用与开发说明

## 引擎

伏羲的内置方案位于 `app/src/main/assets/builtin`。启动时注册 `fuxi_parallel_translator`，librime 调用伏羲候选图译码器，由同一次查询产生 Rime 候选和带分段信息的整句预览。外部方案也使用这个 librime 实例，按方案切换会话。候选刷新使用输入快照和请求序号，过期请求不能覆盖当前编码。

内置白霜索引采用 FXP1 格式，APK 中不压缩，加载时用只读内存映射。内置方案无需在手机上重新编译大型拼音表。自然码双拼使用 FXZ1 索引，复用 FXP1 的文字与词频。构建脚本 tools/fuxi/natural.py 依据白霜 rime_frost_double_pinyin.schema.yaml 的自然码规则转换。四种内置方案和导入方案都使用同一组勾选项。

## Rime 导入与导出

1. 在「输入方案」选择「导入 ZIP」，勾选一个或多个要安装的方案。按 schema_id 识别方案，兼容外包装目录和不同子目录。若只有根目录的 .dict.yaml 或 TSV，会生成表码方案。TSV 第一列为编码，第二列为文字，使用 UTF-8，不保留专用评分和分词规则。
2. 离线解析 YAML 的 dependencies、dictionary、import_tables、import_preset、__include 和 __patch 引用，递归复制前置方案、词典和预设配置。先找主包，缺少时复用本机已导入的源文件和内置预设，仍未找到则列出文件名。可继续选择补充 ZIP，补充包优先于已有本机文件。前置方案会部署到新包中，只有显式勾选的方案进入可用列表。若同一个 ZIP 内的多个方案有同名但内容不同的配置，请分别打包。
3. 部署成功后勾选启用。长按方案可修改本机显示名、混输简称或删除。内置项可通过「恢复内置方案」找回。长按导入项还能编辑 .schema.yaml，保留 schema_id，重新部署通过后替换原包。删除单项时保留共享词表和同包其他方案依赖的配置。移除最后一项会移除整包。导出 ZIP 保存整包源文件，本机别名和勾选状态不随包导出。
4. 每包至多 32 个方案、1500 个文件项，解压总量至多 192 MiB。仅接收 YAML、TXT 和 TSV。只提供 librime 标准组件，依赖 Lua、OpenCC 外部文件、特定桌面按键处理器或其他插件的方案功能可能不完整。不要导入来源不明的配置。导出的方案不含用户词库、缓存或打字记录。

## 自造词与切分

个人词库按实际编码方案分别存储。单选和多选可共用同一方案的学习结果，导入方案按包和 schema_id 隔离。相邻汉字只在同一编码器内组词，英文、标点、原码、方案变化都会断开。例如依次输入五笔「世」「界」、全拼「你」「好」、自然码「中」「国」，只生成「世界」「你好」「中国」三个自造词。连续上屏会保留最近三段用于组词，间隔超过五秒、退格、移动光标或切换输入框后断开。

沿用 Windows 版组词长度限制。两个相邻词可以组合，三到四段要求每段一个汉字，最多八个汉字和 48 码。输入整句时会在同方案的连续编码段中查询个人词库。旧版无法确认来源的组合词不再参与排序，仍能在「词频与学习」中查看或忘记。

## 模型与隐私

- 内置 Student 来自用户提供的 `run-20261214-133100-943615/student.npz`。本地 CPU 默认开启，可选 OpenGL ES 3.1 计算着色器，无法使用时回退 CPU。模型开关对所有已勾选的方案生效。内置译码器提供路径得分，Rime 外部接口没有同量纲分数，使用候选顺序作为先验。对最多八个完整候选或同码替换词组成的句子评分。模型页可选择或删除导入的模型，自动释放的秒数从键盘收起时计算。
- 支持训练脚本生成的四元 Student、五元 FuxiLang NPZ，要求小端 uint32 排序 keys、uint16 counts、float32 参数、32 个隐藏单元。移动端未集成桌面 Qwen GGUF、CUDA 服务和训练环境。
- 应用不申请互联网、麦克风或广泛存储权限。词频学习和打字统计默认开启。密码、邮箱、网址、数字等输入框直接输入，隐私模式和要求禁止个性化的编辑器跳过学习、统计、样本记录和个人排序。键盘不会为采样读取输入框中的上文。
- 两类原文样本默认关闭。开启后可在「数据导出」分别保存 JSONL。选择样本含 created_at、context（空）、input、scheme、candidates、chosen、committed。chosen 从零开始，无法匹配时为 -1。整句文件只含时间、空上下文、编码、方案和上屏文字。导出文件可能含私人信息，按需清除并妥善保管。
- 统计记录候选上屏字数、码长、有效时间、回删及常用字词等汇总数据，超过 5 秒的按键间隔不计入有效时间。词频、统计和两类样本可以独立清除。应用关闭 Android 自动备份。

## 验证

在安装 librime 和 libyaml-cpp.so.0.8 的 Linux 主机上运行 `tools/fuxi/smoke.sh`。设置 JAVA_HOME 为 JDK 17，GRADLE_HOME 为 Gradle 9.6.1 解压路径，JSON_JAR 为 org.json:json:20250517 的 JAR 文件，RIME_LIB 指向含 librime.so.1 的目录。CHECKPOINT 可指定原始 student.npz。另设 GPU_TEST=1 和 GLES_INCLUDE（包含 EGL、GLES3、KHR 头文件）可用 Mesa 检查计算着色器。

测试覆盖实际译码器注册、自然码声母补全及退格、空格简称、键盘布局保存与跨行吸附、离线依赖补齐、单项删除和编辑回滚、混输、独占方案、大小写、词库开关、模型分数、TSV 部署、ZIP 重新导入、多方案自动识别、跨方案排序、选词位置切换、路径拦截、滑动和空格方向判定。桌面 JNI 测试不能验证安卓设备上的窗口、触感、文件选择器或厂商图形驱动。

## 来源与许可

- Android 输入法生命周期和部分工具图标源自 [Fcitx5 Android](https://github.com/fxliang/fcitx5-android/tree/57cb3517dc4da3c03030df84ce19188fc9b356e9)，沿用 LGPL 许可，见 LICENSE。已移除原设置页、插件工程、联网更新和旧候选窗口。
- 伏羲候选图、译码器设计、图标和模型来自提供的伏羲 Windows 工程及模型归档。应用图标使用原版青蓝后天八卦。
- librime 的 C++ 接口头文件取自 [1.16.1](https://github.com/rime/librime/tree/1.16.1)，许可见 app/src/main/cpp/include/LICENSE。Android 静态库与 Boost 头文件由 [prebuilt](https://github.com/fcitx5-android/prebuilt/tree/86ce2c95d42f1132746fbf60c278193aa1f4b758) 提供。
- 五笔来自极点五笔 86 主表 4.3（MIT）。[白霜拼音](https://github.com/gaboolic/rime-frost/tree/fa324e58fc2df99e19c903c33b37c98ab6cc0132) 使用 8105、41448、GB18030-2022、base、ext、others、corrections 七张表和通用配置，不含腾讯及可选细胞词库。英文来自 [Rime Ice](https://github.com/iDvel/rime-ice/blob/main/en_dicts/en.dict.yaml)。白霜、英文与五笔各自许可文本见 app/src/main/res/raw。文件来源及散列值见 tools/fuxi/manifest.json。
