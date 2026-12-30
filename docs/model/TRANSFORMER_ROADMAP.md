# 伏羲共享模型开发交接与训练路线

实现基线为 [ec09d37](https://github.com/cniv14/fuxi/commit/ec09d37112e10910305101dd1198c52de2236f03)。先用合成语料复现，再换自己的授权数据。只训练模型无需 Android SDK。

## 六项长期约定

1. Rime 和伏羲原有引擎负责合法编码、候选召回与切分先验。保留原切分排序、BIN/NPZ 和传统预测作为可选基线和回退。
2. 自训一份因果 Transformer，共享一个 checkpoint、分词规则和词表。排序与预测可独立开启，不各训一套。
3. 直接使用下一 token 概率。给定前文 h，对续写 y 逐项累计 log P(yᵢ | h, y₁…ᵢ₋₁)，再除以 token 数比较。禁止用聊天提示词猜排名。一个 token 不保证是一个词。
4. 多长度候选及合法切分路径可竞争。训练可随机抽取输入边界，推理保持确定性。随新编码更新有限路径，不要求每轮都给出完整句子。
5. 高置信前缀优先供用户确认，低置信尾部留待后文消歧。用户手动锁定优先，绝不自动改写已确认文本。
6. 将明确锁定、主动选词上屏、撤销和重选作为不同强度的偏好证据。未选不等于错误。先离线评测，后续再评估受限强化学习。

## 顺着输入查代码

|入口|当前行为|
|---|---|
|[Android 注册](../../app/src/main/cpp/fuxi/android.cpp) 和 [候选图](../../app/src/main/cpp/fuxi/core.cpp)|内置 fuxi_parallel_translator 在同次查询返回候选与分段预览。检查 tails 暴露的尾部路径，模型无法凭空补回已剪掉的边。|
|[方案与会话](../../FUXI.md)|混合模式下外部 Rime 方案复用同一 librime 实例，逐方案切换会话查询。纯血 Rime 仍由原生会话处理按键、选择和提交。|
|[键盘调度](../../app/src/main/java/cn/fuxi/input/fuxi/FuxiKeyboard.kt) 和 [候选映射](../../app/src/main/java/cn/fuxi/input/fuxi/CloudProtocol.kt)|先呈现原结果。焦点内按编码和方案筛选，保留原候选引用与无关位置。切换上下文后过期结果不能覆盖新输入。|
|[端侧推理](../../app/src/main/java/cn/fuxi/input/fuxi/NextTransformer.kt)|semantic 为候选打分。refine 可选复核未确认路径。预测从下一字分布出发有限续写，按词表边界筛选，点选后继续预测。|

**现阶段边界**：默认不跨切分复核。打开后每轮从原路径和引擎备选中最多取四种不同文本，要求编码完整覆盖且至多八字。路径分数为平均 log 概率减 0.35 × 从零起的原序号。领先第二名至少 0.75 才能替换原路径。这个差值是经验门槛，不是 75% 置信度。同文不同切法仍保留原序。现可保留相邻两轮之间的分支评分，仍不维护完整路径图，也不自动锁定高置信前缀。

### 相邻输入如何复用

Android 读取内置译码器 tails 的分段、方案和有限数值分数。原始分只属于当轮候选图，不跨方案比较，也不二次叠加到 Student 已排好的顺序。外部方案若没有可比的原分则留空。

仅当启用共享切分复核且处于普通输入时，键盘保留上一轮最多四条分支。下一轮须是同一请求序列内追加一个编码，方案、已锁部分、模型实例、左文均相同。引擎必须在新图中再次给出完全相同的前缀分段（文字、编码和方案逐段相同），才可复用其对数概率和，接着计算新增部分。新图未给出的旧路径不能复活。即使上一轮置信不足也可以保留评分。删码、改边界、选词、切换方案或编辑会话后不能复用旧分。此优化节省重复前向计算，不扩大召回，也不是 Transformer KV 缓存。

## 在电脑复现

已有仓库先检查 git status，保留本地修改。新目录可执行下列 Bash 命令。推荐 Python 3.11 或更新版本，示例用 NumPy 2.3.5。

```bash
git clone -b dev/glass-34-3-stats-backup https://github.com/cniv14/fuxi.git
cd fuxi
python3 -m venv ../fx-env
source ../fx-env/bin/activate
python -m pip install numpy==2.3.5
export OPENBLAS_NUM_THREADS=1
out=$(mktemp -d)
echo "$out"
t=tools/fuxi
python "$t/shared_lm.py" "$t/shared_demo.jsonl" "$out/base.bin" --steps 60 --batch 16 --depth 2 --lr .003 --limit 6000 --seed 17 --eval "$t/shared_eval.jsonl"
python "$t/shared_lm.py" "$t/shared_demo.jsonl" "$out/pref.bin" --feedback "$t/shared_feedback.jsonl" --eval "$t/shared_eval.jsonl"
```

[训练器](../../tools/fuxi/shared_lm.py) 随机抽取预测位置，用左侧最近十字训练下一字交叉熵。自训 FXT2 按基本汉字编码，多字词用于确定续词边界。每次从头训练，保存 .npz 并重载检查，再导出 .bin。将输出移至个人模型目录，连同源码 SHA、语料许可和摘要、命令、随机种子及验证结果一起存档。没有优化器续训状态，训练 .npz 不能作为 Student 排序文件导入。

### 换数据前

每行一个 UTF-8 JSON 对象。先按来源或文档分割再生成训练窗口，避免相邻句泄漏到验证集。

- [语料](../../tools/fuxi/shared_demo.jsonl) 示例 `{"split":"train","words":["今天","天气","晴朗"]}`，另留 valid 行。仅用 U+4E00–9FFF 基本汉字。
- [排序评测](../../tools/fuxi/shared_eval.jsonl) 示例 `{"left":"天气","options":["苹果","晴朗"],"gold":"晴朗"}`。options 按原顺序提供同一编码范围的合法候选。该评测不运行真实召回。
- [可选反馈](../../tools/fuxi/shared_feedback.jsonl) 使用唯一 id。lock、pick 含 left 和 chosen，分别最多十字和六字。undo 的 target 指向尚有效的旧事件，correct 还须提供相同前文和不同选择。锁定、纠正按字权重 3，点选 1，每批反馈最多四分之一。属于监督重采样，尚未部署线上 RL。
- 仅使用允许训练的自有或授权语料，另查权重再分发许可。不要提交私有语料、日志、凭据和反馈记录。当前无自动偏好采集、上传或后台训练。将来采集须明确选择加入，并排除密码、无痕、敏感字段。

### 接入和验证

本机进入「输入方案 → 模型推理 → 上屏后预测 → 导入预测模型」，选择不超过 5,000,000 字节的 FXT2 .bin。在「选择排序模型」和「上屏后预测」分别选「端侧共享 Transformer」。确认使用同一个文件。先关闭增量复核建立对照，再打开比较。无需联网。

自建服务是独立可选路径。按 [README](../../README.md) 在 AI 服务配置 HTTPS /v1/chat/completions 地址和模型，分别授权排序和预测。实际调用同源 /v1/completions，排序要求批量 echo、max_tokens=0、logprobs=1，预测要求 top_logprobs、max_tokens=4、logprobs=5。只提供聊天接口不够。联网会发送有限上下文，重排还会发送候选。仓库未附 FXT2 服务端加载器，不能直接把 .bin 填进服务地址。

在已配置 Android SDK 的开发机执行 `./gradlew :app:compileReleaseKotlin`，设置 JAVA_HOME、GRADLE_HOME（对应 Gradle 发行目录）及 JSON_JAR（org.json 的 JVM jar），执行 `bash tools/fuxi/test-shared.sh`。该脚本用两个临时模型检查 Kotlin 排序、预测、路径修正与回退、事件回放，并输出 30 组排序加预测的 JVM p50/p95。完整原生回归另见 [smoke.sh](../../tools/fuxi/smoke.sh)。

## 回放与不退化检查

在 Linux 上按上节准备好 release Kotlin 类、NumPy、JDK 17、Gradle 9.6.1 和 org.json 20250517。原生脚本还需要 g++、librime.so.1 和 libyaml-cpp.so.0.8，非默认库目录用 RIME_LIB 指定。仓库根目录执行：

```bash
FUXI_SHARED_REPLAY=1 bash tools/fuxi/smoke.sh
```

- [原生回放](../../tools/fuxi/Smoke.kt) 逐键查询全拼、五笔和自然码，删最后一码后重输。要求目标仍可召回、前后结果相同、每条路径完整覆盖键序。另测 nihaoma 锁定「你好」保留 ma、合并 ni+hao、再拆回 ni，以及 nihao 多种尾边界。
- [五组对照](../../tools/fuxi/GraphReplay.kt) 使用真实全拼召回与内置 Student、合成训练的两份 FXT2。native 关闭 Student，student 开启，shared 加同范围排序，incremental 加分支复核，feedback 换用偏好权重。每组打印最终词位次、句子、复用次数及待评候选数。eligible 包含词表外项，不代表模型实际成功评分数。目标不能消失，Student 首选正确时新增后端不得降位，不能替换候选对象或引入新路径。
- [合成分支](../../tools/fuxi/SharedSmoke.kt) 单测 x → xy、删码、不同左文、方案和模型变化、路径消失。核对逐分支分数与完整重算一致。工具绕过手机调度和 45 ms 限时，不将 JVM 成绩当作手机延迟。

### 首轮回放记录

全拼 tianqi、qinglang、pingguo 逐键输入并删码重输。五组均为 3/3 首选命中，合成小模型在这些序列没有命中可复用前缀，不能据此认定排序提高。另用内置 fuxi_next.bin 对 nihao、tianqi、zhongguo 各自追加 a/e/o/m/d/s/h/w，24 组里累计命中 8 条分支前缀（按分支计，不是按帧计），逐分支累计值和最终选择与从头计算全部一致。若完全没有命中则测试失败。这个检查不保证每种方案都有收益，也不能换算成真机节省的毫秒数。

## 评测、回滚与下一步

合成 smoke 在十个词表内目标字上，基础版 top1/top5 为 9/10、10/10，反馈版为 8/10、10/10。两组候选原序命中 1/2，两模型均 2/2。仅证明链路可用，偏好可能损伤通用预测。未验证大语料、真实手机延迟或自建服务。退化时先关复核，再选回旧文件或传统后端；保留旧文件，使用新文件名做实验。

1. **先建可回放评测集**。对比原引擎、Student、共享模型、加复核、加偏好五组。按短码、长码、混合方案分别记录召回率、首选命中、下一词 top-k、未登录字比例、切分边界 F1、候选跳动次数及手机 p50/p95、峰值内存。已有小型夹具，下一步扩大到外部混合方案及真机操作序列。
2. **再做增量解码**。在引擎端保留边界、方案和原分数，按会话复用未确认前缀。删码或换方案时丢弃失效分支。测试同文异切、低置信后修正、锁定不动、超时回退和纯血会话隔离。置信门槛由留出集校准。
3. **最后试偏好策略**。先离线验证成对偏好损失与下一字损失混合。若做 contextual bandit，探索只限合法候选，保留原先验和低置信回退，禁止自动提交。任何锁定破坏、越权采集或已确认文本变化都阻止上线。
