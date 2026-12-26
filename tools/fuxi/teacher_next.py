"""Offline soft targets from Qwen3 Base. No editor data used."""
import torch,json,re,random,sys,bz2
from pathlib import Path
from transformers import AutoTokenizer,AutoModelForCausalLM
torch.set_num_threads(8)
path,corpus,dest=sys.argv[1:]
tok=AutoTokenizer.from_pretrained(path,local_files_only=True)
model=AutoModelForCausalLM.from_pretrained(path,local_files_only=True,dtype=torch.float32).eval()
subjects="""世界最高峰 地球上最高的山 世界上最高的山峰 世界上最高的山 世界上最高的山脉 世界上最大的海洋 世界上最大的国家 世界上最大的沙漠 世界上最大的热带雨林 世界上最大的岛屿 世界上最深的湖泊 世界上最高的高原 中国最长的河流 我国最长的河流 中国的首都 中国首都 中华人民共和国的首都 法国的首都 英国的首都 美国的首都 意大利的首都 德国的首都 俄罗斯的首都 日本的首都 韩国的首都 印度的首都 加拿大的首都 澳大利亚的首都 泰国的首都 西班牙的首都 巴西的首都 四川的省会 广东省的省会 浙江省的省会 江苏的省会 山东省的省会 湖北的省会 湖南省的省会 地球的卫星 地球唯一的天然卫星 太阳系最大的行星 离太阳最近的行星 离地球最近的恒星 水的化学式 二氧化碳的化学式 圆周率 圆的面积 光的速度 一加一等于 一年有多少个月 一小时有多少分钟 一分钟有多少秒 中国的国旗 中国的国歌 中秋节 端午节 春节 《红楼梦》的作者 《西游记》的作者 《三国演义》的作者 《水浒传》的作者 《静夜思》的作者 唐代诗人李白 床前明月光 春眠不觉晓 人工智能 机器学习 深度学习 大语言模型 神经网络 输入法 计算机 编程语言 安卓系统 牛顿第一定律 光合作用 氧气的化学式 人体最大的器官 世界上最大的动物 陆地上跑得最快的动物 中国的国宝""".split()
prompts=[s+end for s in subjects for end in ('','是','是什么','是哪','是哪个','是哪里','是什')]
prompts += '今天的天气 今天晚上 明天早上 你觉得 我觉得 你知道吗 我想知道 什么是 你知道 我不知道 这个问题的答案是 我的名字是 我们一起 不好意思 谢谢你 可以帮我 你现在 我喜欢吃 我最喜欢的水果是 这个输入法 什么时候 怎么样 我想去 你好 请问 为什么 怎么办 这个功能 你的意思是 我们可以 一般来说 我们应该 如果你 有什么'.split()
rng=random.Random(13)
with bz2.open(corpus,'rt',encoding='utf8') as f:
 rows=[s for line in f for s in re.findall('[一-鿿]{5,}',line.rstrip().split('\t')[-1])]
prompts+= [s[:rng.randint(2,min(len(s)-1,10))] for s in rng.sample(rows,1400)]
prompts=sorted(set(prompts),key=len)
tok.padding_side='left'
if tok.pad_token_id is None:tok.pad_token=tok.eos_token
with torch.inference_mode(),open(dest,'w',encoding='utf8') as f:
 for j in range(0,len(prompts),48):
    batch=prompts[j:j+48]
    x=tok(batch,padding=True,return_tensors='pt',add_special_tokens=False)
    y=model(**x,use_cache=False,logits_to_keep=1).logits[:,-1,:len(tok)]
    vals,ids=(y/1.15).softmax(-1).topk(48)
    for s,pr,ix in zip(batch,vals.tolist(),ids.tolist()):
        words=[(tok.decode([i]),round(p,7)) for i,p in zip(ix,pr)]
        words=[(w,p) for w,p in words if re.fullmatch('[一-鿿，。？！、：；a-zA-Z0-9]{1,6}',w)]
        f.write(json.dumps([s,words],ensure_ascii=False)+'\n')
        if s=='世界最高峰是':print(s,words[:10],flush=True)
    f.flush()
    if j%240==0:print(j,len(prompts),flush=True)
