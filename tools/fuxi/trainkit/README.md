# FuxiLang 本地训练工具

支持 Python 3.10+、NumPy、PyTorch 2.x。安装与你硬件匹配的 PyTorch 后，在解压目录运行。默认检测 CUDA，没有 CUDA 时用 CPU。无需 Android 工程或签名证书。

## 先跑通流程

```powershell
python -m pip install numpy torch
python train.py --size 4m --text sample.txt --soft soft.jsonl --pairs pairs.jsonl --steps 2 --batch 2 --every 1 --out runs/smoke
```

示例概率为手写测试数据。两步训练仅用于检查流程。输出目录必须是新目录，防止覆盖模型。每隔指定步数和训练结束时导出 FP32 .fxlm，可在伏羲模型推理页面导入。临时目录中间模型可直接作为 --base 继续训练，优化器和步数会重新开始。

## 换一个教师模型

在另一个终端用支持原始 completion 概率的 llama.cpp 加载自己的 GGUF 模型。根据硬件调整 GPU 层数。可用环境变量 LLAMA_API_KEY 连接开启鉴权的本地实例。

```powershell
llama-server -m "D:/Models/teacher.gguf" --host 127.0.0.1 --port 18357 -ngl 99 -c 4096
```

```powershell
python teacher.py --text corpus.txt --out teacher.jsonl --limit 5000
python train.py --base FuxiLang270101-100m.fxlm --text corpus.txt --soft teacher.jsonl --steps 1600 --batch 4 --every 400 --out runs/experiment01
```

使用 UTF-8 纯文本，每行一句或一段。每行随机抽一个最多 128 字的前缀，收集下一个 token 的概率，写入 JSONL。重复运行会跳过已有前缀。更换教师时用新输出文件。只连接本机回环地址。不要把私人输入日志当作可公开语料。

使用其他推理框架时也可直接生成 soft.jsonl 同格式的 [前缀, [[词元,概率], ...]]。概率使用 0 到 1 的数值。训练时按词元首字符聚合并归一化，跳过字表外的词元，不用聊天模板。分词器输出要先解码为真实文本，不能直接用 token ID。包内未附教师模型和原始语料。

## 训练与兼容范围

- 从 [GitHub 模型库](https://github.com/cniv14/fuxi/releases/tag/models) 取 FP32 .fxlm 作为 --base，沿用原有字表和网络尺寸。也可用 --size 4m、10m、25m、50m、75m、100m 从头训练，参数量按实际数值命名。不可把任意 GGUF 文件直接改名为学生模型。
- --text 支持多个文件。--soft 和 --pairs 可独立省略。--pairs 每行 [前文,正确续写,困难负例]，按平均对数概率比较两条续写。用于同码歧义、术语和混输错误样本。完全相同文本的不同切分应由译码器评分，不能当作字符模型的负样本。请另外留出独立评测集。
- 采用 144 位置、32 维注意力头，最多 128 字训练前文。字符按内置 alphabet.txt 编码。避免改变前四个保留符号。每个训练批次的文本损失加 0.25 倍软标签损失及 0.2 倍对比损失。初始学习率默认从头 0.0003，续训 0.00004，可用 --lr 覆盖。
- 训练采用 FP32，支持 --device cpu 或 cuda。显存紧张先降低 --batch。训练文本会编码到内存，大语料建议按文件分阶段续训。每个 100m 权重约 381.5 MiB。工具只保存模型权重。
- 当前是独立整理的便携训练入口，保留了 Android 兼容的网络和文件格式。与历史实验的语料配比、学习率调度及扩宽初始化有区别，不能复现旧训练的精确权重。
