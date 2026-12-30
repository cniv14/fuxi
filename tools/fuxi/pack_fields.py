"""Refresh the handbook's field index from both shipped schemas. No external dependencies."""
import json
from pathlib import Path

DOC=Path(__file__).resolve().parents[2]/"docs/packs"
MARKER="## 清单字段索引"
LABELS={"string":"字符串","number":"数","integer":"整数","boolean":"布尔","array":"数组","object":"对象"}


def index(schema):
    lines=["字段路径 | 类型和约束 | 在父项中必填","---|---|---"]
    def visit(rule,path,required=False):
        if not isinstance(rule,dict):
            return
        tags=[]
        if "$ref" in rule:
            tags.append("见定义 "+rule["$ref"].split("/")[-1])
        if "type" in rule:
            tags.append(LABELS[rule["type"]])
        for k in ("const","enum","pattern","default","minimum","maximum","minLength","maxLength",
                  "minItems","maxItems","minProperties","maxProperties","dependentRequired","propertyNames"):
            if k in rule:
                tags.append(k+"="+json.dumps(rule[k],ensure_ascii=False,separators=(",",":")))
        if tags:
            lines.append(f"`{path}` | `"+" · ".join(tags).replace("|",r"\|")+"` | "+("是" if required else "否"))
        for key,sub in rule.get("properties",{}).items():
            visit(sub,path+"."+key,key in rule.get("required",[]))
        visit(rule.get("additionalProperties"),path+".*")
        visit(rule.get("items"),path+"[]")
        for op in ("oneOf","anyOf","allOf"):
            for i,sub in enumerate(rule.get(op,[])):
                visit(sub,path+f"({i+1})",required)
    visit(schema,"pack",True)
    for k,sub in schema.get("$defs",{}).items():
        visit(sub,k)
    return "\n".join(lines)


def appendix():
    text=MARKER+"\n\n由 tools/fuxi/pack_fields.py 生成。pack 为根，[] 为元素，* 为映射键，圆括号为备选分支序号。定义名在各表下部。必填只针对所在分支，互斥、跨字段约束和缺省行为见正文及对应 Schema。\n"
    for api,file in [(2,"pack2.schema.json"),(1,"pack.schema.json")]:
        text+=f"\n### [API {api}]({file})\n\n"+index(json.loads((DOC/file).read_text(encoding="utf-8")))+"\n"
    return text


if __name__=="__main__":
    book=DOC/"HANDBOOK.md"
    book.write_text(book.read_text(encoding="utf-8").split(MARKER)[0].rstrip()+"\n\n"+appendix(),encoding="utf-8")
