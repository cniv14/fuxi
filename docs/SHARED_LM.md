# 用一个端侧 Transformer 做排序和下一词预测

> **先确认版本**　已发布的 0.2.0beta0 可导入 FXT1 / FXT2 做下一词预测，排序仍用 Student / FuxiLang。预测和排序同时选择「端侧共享 Transformer」是开发分支功能，需要包含该功能的新版 APK。电脑上用 Python 和 NumPy 训练合成语料无需 Android SDK。下文涉及共享模式的手机操作按开发版说明。


## 快速上手

进入输入方案 → 模型推理。在「上屏后预测」选择内置模型，或用「导入预测模型 · FXT1 / FXT2」载入自训 .bin。选择模型会开启预测，只做排序时可再关闭预测。在预测和「选择排序模型」分别选择「端侧共享 Transformer」，开启需要的功能并保留排序方案勾选。两处引用同一个预测模型。原 Student BIN/NPZ 和联网概率服务仍可另选。共享模式在设备推理，不需要网络授权。

## 训练与回滚

仓库根目录，Python 3.10+ 和 NumPy，使用独立输出文件名。用自己有权使用的文本替换合成样例。

```sh
cd tools/fuxi
export OPENBLAS_NUM_THREADS=1
python3 shared_lm.py shared_demo.jsonl v1.bin --steps 60 --batch 16 --depth 2 --lr .003 --seed 17 --limit 6000 --eval shared_eval.jsonl
python3 shared_lm.py shared_demo.jsonl v2.bin --eval shared_eval.jsonl --feedback shared_feedback.jsonl
```

- 语料每行一个 JSON，例如 `{"split":"train","words":["天气","晴朗"]}`。留出独立 valid 行。仅基本汉字 U+4E00–9FFF。词表按字建模，另存多字词供续词边界判断。训练随机抽取不同字位置，输入最近十字，右侧留空，交叉熵监督下一字。64 维、4 头、2–4 层。训练器面向小型实验，数据装入内存。
- 同名 .npz 保存参数与词表，重载核对后输出 FXT2 .bin。只导入后者，限 5,000,000 字节。新版 .npz 包含 Adam 和随机数状态，不能作为 Student 文件导入。保留旧模型和训练参数，新版本另取文件名。退化时选回原文件，关闭切分复核或选回传统后端。
- 可选偏好见 shared_feedback.jsonl。每条唯一 id，lock 手动锁定、pick 主动点选，left 为前文最多十字，chosen 为词表内一至六字。undo 按 target 撤回仍有效的原事件，correct 替换相同前文下的旧选择。只用主动反馈，未选项不当负例。按字重采样，锁定及纠错权重 3，点选 1，反馈占每批最多四分之一。没有自动采集、上传、在线强化学习或后台更新。
- 评测文件每行提供 left、同一编码范围内按原序排列的 options 和 gold。比较首选命中和验证集词表内下一字 top1/5。合成样例原序 1/2，两模型均 2/2，但加反馈后下一字首选从 9/10 降到 8/10。请用独立真实授权语料再决定是否采用。编译 release Kotlin 后设置 JAVA_HOME、GRADLE_HOME、JSON_JAR，从仓库根目录执行 `bash tools/fuxi/test-shared.sh`，检查训练、重载、Android 推理、切分回退、反馈撤回和 JVM 耗时。

## 未确认内容的处理

默认保留原切分，仅重排焦点内同方案同编码候选，使用逐字条件对数概率均值，保留原始候选引用。预测从下一字概率出发有限续写，点击才上屏，随后可继续预测。

可另开「增量复核未确认的切分」。每次输入从原生引擎已给出的路径重新选最多四种不同文本，要求完整覆盖当前未确认编码、最多八字。用平均对数概率减去 0.35 × 原序号，领先第二名至少 0.75 才换掉原路径。低置信、取消或缺少合法备选时沿用原结果，后续输入可再评估。相同文字不同切法保留原先顺序，不生成额外编码、不随机改写、不回改已确认内容。相邻轮次还可逐边验证并补入最多两条未列出的延展，延展领先门槛 1.25，详见[回放说明](model/TRANSFORMER_ROADMAP.md)。这里只使用引擎暴露的有限边，并未维护跨轮完整切分图。

## 断点与纠错微调

在仓库根目录运行，环境配置见[电脑训练交接](model/TRANSFORMER_ROADMAP.md)。每次选择新输出名，目录须支持硬链接。用个人持久目录保存结果，训练前检查磁盘空间。
导出的 FXT2 `.bin` 先写入输出目录下的临时文件，关闭后逐字节回读，通过才创建最终文件名。写入失败或同名冲突不会覆盖已有模型。断点 `.npz` 与模型分别保存，若只有断点成功，请保留它，排除存储问题后换新输出名续训。

```bash
export OPENBLAS_NUM_THREADS=1
t=tools/fuxi
out="$(mktemp -d "$HOME/fxt-run.XXXXXXXX")"
echo "$out"
python3 "$t/shared_lm.py" "$t/shared_demo.jsonl" "$out/base.bin" --steps 60 --save-every 20
python3 "$t/shared_lm.py" "$t/shared_demo.jsonl" "$out/resumed.bin" --resume "$out/base.step20.npz" --steps 40
cmp "$out/base.bin" "$out/resumed.bin"
python3 "$t/shared_lm.py" "$t/shared_demo.jsonl" "$out/tuned.bin" \
  --finetune "$out/base.npz" --feedback "$t/shared_feedback.jsonl" \
  --eval "$t/shared_holdout.jsonl" --pair-weight .1 --lr .0001 --steps 8 --save-every 3
python3 "$t/shared_lm.py" "$t/shared_demo.jsonl" "$out/more.bin" \
  --resume "$out/tuned.step3.npz" --feedback "$t/shared_feedback.jsonl" \
  --eval "$t/shared_holdout.jsonl" --pair-weight .1 --lr .0001 --steps 5
python3 "$t/test_resume.py"
```

- **断点续训**。steps 表示追加步数。save-every 默认 0，开启时按累计步数保存中间 .stepN.npz，末步存同名 .npz。恢复权重、Adam 一二阶矩、步数和 NumPy 随机状态。需保持语料与反馈文件字节、词表、深度、种子、批量、学习率、词表上限和成对权重一致。评测文件不参与梯度。位级复现只在相同环境、相同数学库和线程配置下验证。
- **另起微调**。finetune 复制已有权重和词表，重置优化器与随机序列，保留原语料和架构。必须提供有效反馈和排序评测文件，可改变学习率、种子与批量。新版存档不使用 pickle，验证内部摘要、数据指纹、形状与数值后才加载。校验不能证明来源可信。旧版缺少状态的 .npz 不可直接恢复，原有 .bin 仍能端侧使用。存档体积限 32 MiB，先在同目录写临时文件，重读核验后以硬链接发布；中断后选最近完整断点，换输出名。
- **成对损失**。pair-weight 范围 0–1，默认 0。正值时每步抽一条仍有效的 correct，按同一左文计算新旧词逐字平均 log 概率差 Δ，在原加权下一字交叉熵上加权叠加 log(1+exp(−Δ))。仅明确被纠正的旧词是相对负例，未点候选不参与。撤销不会自动消除已训练权重中的影响，需从反馈前的干净版本重新训练。没有自动采集或在线 RL。
- **回滚**。对比源模型与结果的验证集下一字 top1、top5 和可选排序首选命中数。任何一项下降，输出 KEEP SOURCE，仍导出实验文件供分析，不自动替换。保留旧文件并选回原模型。示例排序上下文与反馈分离，仍是同一合成语料域。正式训练需按来源分离训练、验证和偏好评测，不能拿反馈本身验收。

[固定分母的原生菜单回放与覆盖率说明](model/TRANSFORMER_ROADMAP.md#固定分母的原生菜单回放)
