# beta9.19 候选分支与预测中断

100m FP32 单字与短分支计算复用激活输入。上屏预测与编码搜索使用独立的取消信号。新输入到来时可以中断未完成的预测，保留已算完的缓存行。

在仓库根目录执行以下命令进行桌面对照。关闭浮点融合便于逐位检查，实际性能取决于设备和编译参数。

```sh
g++ -std=c++17 -O2 -march=native -ffp-contract=off -pthread tools/fuxi/projection_bench.cpp -o bench
./bench FuxiLang270101-100m.fxlm --remainder
g++ -std=c++17 -O2 -march=native -pthread tools/fuxi/prediction_cancel.cpp -o cancel
./cancel FuxiLang270101-100m.fxlm
```

# beta9.17 权重检查与续词

大型 FP32 模型使用向量化权重检查，合并长上下文的短尾批次。中文续词允许两个置信度接近的结尾同时出现，保留单字选项。

在仓库根目录运行以下命令，核对权重范围、无穷值和 NaN 的处理。计时只包括内存中的权重检查。

```sh
g++ -std=c++17 -O2 -march=native -pthread tools/fuxi/weight_check.cpp -o weight_check
./weight_check FuxiLang270101-100m.fxlm
```

# beta9.16 中文续词与分块计算

本地中文预测按概率扩展至多十个字，保留单字和最多八项选择。输入框历史限最近 128 字。大型 FP32 模型对相邻输出行复用输入数据。

桌面逐位对照可在仓库根目录运行

```sh
g++ -std=c++17 -O2 -march=native -ffp-contract=off -pthread tools/fuxi/projection_bench.cpp -o bench
./bench FuxiLang270101-100m.fxlm --tiles
```

# beta9.15 缓存管理与候选分支恢复

分支缓存最多保留 96 条。新计算成功后按最近使用时间淘汰旧条目，取消时只丢弃未完成的条目。切换分支时，只有完整前缀相同才恢复对应的 KV 行。

在仓库根目录运行以下命令，检查满缓存、取消恢复和切换分支。计时仅含桌面原生推理。

```sh
g++ -std=c++17 -O2 -march=native -pthread tools/fuxi/cache_pressure.cpp -o pressure
./pressure FuxiLang270101-100m.fxlm
```

# beta9.14 译码与预测缓存共享

大型 FP32 模型在同一输入框内按完整 token 序列复用未经归一化的输出，保留 Kotlin 端的概率计算。首字显示后，若父序列的 KV 仍在，合并计算两到三个符合条件的中文续词分支。切换输入框后清空缓存。

在仓库根目录运行以下命令，对照缓存命中、分支计算、改字、截短和滑动窗口。计时仅含桌面原生推理。

```sh
g++ -std=c++17 -O2 -march=native -pthread tools/fuxi/prediction_bench.cpp -o prediction_bench
./prediction_bench FuxiLang270101-100m.fxlm
```

# beta9.13 短序列与候选分支加速

大型 FP32 模型在处理 2 到 7 个位置时复用权重读取。ARM64 为每个位置保留独立的 NEON 累加器，桌面实现复用八路计算。单个位置继续使用原始点积。

按下文编译后运行 `./bench FuxiLang270101-100m.fxlm --siblings` 对照共享前缀的两条和三条候选分支，或用 `--short` 对照短序列。桌面结果不能代表手机实测。

# beta9.12 长上下文推理

大模型 FP32 矩阵计算将连续八个位置的输入交错存放，复用每次读取的权重。ARM64 保留原来八路累加和归约顺序。不足八个位置的部分沿用逐行点积。

按下文编译后运行 `./bench FuxiLang270101-100m.fxlm --packed`，对照并行计算开启八路处理前后的耗时和输出。桌面结果不能代表手机实测。

# beta9.11 大模型并行推理

映射加载的 576 和 768 维 FP32 模型按输出行分块。调用线程与最多两个常驻辅助线程共同计算，每轮完成后再复用输入和输出。取消时等待所有线程停止写入，再回滚未完成的缓存。小模型及量化路径沿用原实现。

在仓库根目录运行以下命令，检查串行与并行路径的输出分数并对比耗时。-1 表示复用前 127 个位置，重新计算最后一个位置。计时不含文件读取。

```sh
g++ -std=c++17 -O2 -march=native -pthread tools/fuxi/projection_bench.cpp -o bench
./bench FuxiLang270101-100m.fxlm
```

以下是上一版的搜索机制与回放说明。

# FuxiLang 模型与译码器交接记录

## 版本

上一版为 Android 0.2.0beta9.7，提交 46ffe0b21fcc2e08a1fe9716a50debb4457cee41。0.2.0beta9.9 的改动在 C++ 端。Android「模型推理」选择本地 Transformer 和兼容模型后打开「神经译码搜索（实验）」。单字使用传统译码的开关仍有效。当前仅在满足条件的字母编码和混输路径中启用，纯 Rime、手动切分、纠错边等没有切换到新搜索。

## 模型侧

训练包支持 llama.cpp 本地 completion 教师，也可从其他模型导出 soft.jsonl。建议保留现有字表并从 100m FP32 继续，提交实验时记录教师名称、语料版本、训练步数和模型文件的 SHA-256。保留一份未参与训练的盲测集。不要把原始输入日志、账号和 API 密钥交给外部服务。

用 pairs.jsonl 训练同码、同音和混输错误。每条为 [已上屏文字, 正确续写, 错误续写]，两条续写应当在相同编码下合法且文本不同。若两种切分输出完全相同的文字，模型得到的字符概率也相同，应在译码器侧用分词边界标注、词频和路径分数处理。

## 译码侧

1. core.cpp 按编码公共前缀复用可复用的词边，仍会重新组装候选图。保留传统首屏。
2. guided.h 先加入个人编码词条，按反向 DP 估值剩余编码。正向逐字符扩展，用同一前缀的 Transformer 分布评分合法出边。每个文字前缀最多保留三种切分，下一轮最多三个不同前缀。
3. lang.cpp 使用 mmap、KV 行和前缀分支缓存。驻留在 KV 中的共同父前缀可让最多三个同层子节点共用一次按层的 FP32 权重遍历。其他路径走原有计算。
4. 预算按轮检查。若已完成至少一轮，允许用反向 DP 补齐未评分后缀，完整消耗合法编码且不超过 128 字才可返回。尾部不额外伪造语言模型证据。没有完成任何轮次时保留传统结果。

## 检查与遗留问题

在 fx-glass 根目录运行以下命令。替换模型路径，保持断言开启。Windows PowerShell 输出中文可设为 UTF-8。

```powershell
g++ -std=c++17 -O2 -march=native tools/fuxi/guided_test.cpp -o check.exe
./check.exe
g++ -std=c++17 -O2 -march=native tools/fuxi/guided_replay.cpp -o replay.exe
./replay.exe ./FuxiLang270101-100m.fxlm --batch
./replay.exe ./FuxiLang270101-100m.fxlm --mixed
./replay.exe ./FuxiLang270101-100m.fxlm
```

100m 桌面回放通过空、5 字和 128 字前文的分支测试，逐词元检查相对 logits 误差低于 0.0001。以下是单次回放观察，不能据此估算总体准确率或手机性能。

| 编码 | 实际结果 |
|---|---|
| woaishanglexuexi | 我爱上了学习 |
| liangzijiuchan | 量子纠缠 |
| yij | 就是 |
| woxihuanpython | 我喜欢python |
| qjbfkcqriijsjpingguo | 我最喜欢的水果是苹果 |

## beta9.9 混输检查

传统首屏和预测器不受本次改动影响。导出给神经译码器的候选图对五笔简码和全码边加入已有词频信号，系数为 0.65。整段直达边、已学习的词条和已经带有频率的组合边跳过此步骤。此信号同时作用于正向搜索和反向 DP，未加入特例。

--mixed 使用 100m 模型，每次清空搜索缓存，把新推理次数分别限制为 1、4 和 384 次，时间上限放宽至 60 秒来隔离变量。两种苹果编码、yij、woaishanglexuexi 共 12 项命中预期首选。断言会检查编码覆盖，失败返回非零退出码。

| 测试 | 结果 |
|---|---|
| qjbfkcqriijsjpingguo | 我最喜欢的水果是苹果 |
| qjbfkcqriijsjagjs | 我最喜欢的水果是苹果 |
| yij | 就是 |
| woaishanglexuexi | 我爱上了学习 |

另一次默认预算的桌面回放中，混输苹果样例耗时约 59 ms，全五笔约 179 ms。95 ms 是软预算。根据上一轮耗时和下一批中未缓存的前缀数决定是否开启新一轮。首批耗时不可预知，单次前向尚不能中途停止。不同机器和缓存条件会影响结果。需要继续在真机测量延迟分位数、内存和能耗。以上是小规模功能验证，不代表总体准确率。

## beta9.10 旧请求中断

新编码请求到来后，旧请求在矩阵分块边界检查是否需要退出。中途取消时放弃本批未完成的 KV 行，保留此前完整的分支。缓存首字命中时仍允许当前请求完成首批新推理，后续轮次按软预算退出。

在上一节的编译步骤后，可运行 `./replay.exe ./FuxiLang270101-100m.fxlm --interrupt` 和 `./replay.exe ./FuxiLang270101-100m.fxlm --warm-root`，分别检查中断恢复和缓存命中后的歧义处理。桌面回放通过，95 ms 不保证为延迟上限。
