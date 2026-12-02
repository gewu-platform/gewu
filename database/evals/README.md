# 检索评测语料与评测集（V2.12.0 R1）

> 检索质量评测的固定资产：语料（corpus）→ 评测集（cases）→ 基线（baseline.json）→ 评测 runner。
> 归属：`docs/plan/V2.12.0-PLAN.md` R1（T1.0~T1.3）。详见 `docs/DEPLOY.md` §发布门禁步骤。

## 目录结构

```
database/evals/
├── corpus/                  # 固定评测文档集（T1.0）：4 类场景的中文单段文档
│   ├── 格物平台架构说明.md        # 专有名词场景
│   ├── 青梧协作公约.md            # 专有名词场景
│   ├── 青云X300路由器技术手册.md   # 型号场景
│   ├── 恒峰H9无人机参数手册.md     # 型号场景
│   ├── 订单增量同步脚本说明.md     # 代码片段场景
│   └── 员工差旅报销制度.md         # 自然语义场景
├── cases/retrieval-cases.json  # 检索评测集（T1.1）：72 条，四类各 ≥10
├── cases/answer-golden.json    # 回答质量黄金集（R4/T4.1）：24 条，四类场景，要点从语料可推导
├── baseline.json               # 检索基线快照（T1.3）：按检索路径分层，随仓维护
├── answer-golden-baseline.json # 回答基线快照（R4）：paths.answer 层，首次门禁为 NO_BASELINE（不判失败），人工确认后显式补录
└── bootstrap_corpus.ps1        # 语料 bootstrap 脚本（HTTP 上传 → 等索引 → 触发评测）
```

## 断言锚定规则（重要）

期望命中以 **「文档名 docName + chunk 内容摘要前 16 位 contentDigest（SHA-256, UTF-8）」** 表达。
**禁止使用 chunkId**——新库迁移重放后 chunk 主键不稳定。

因此语料有硬约束（违反会立刻被 `CorpusCasesConsistencyTest` 拦下）：

1. **每篇语料必须是单段落、无空行、全文 ≤800 字符**（`DocumentParseService` 对 <50KB
   文档按 800 字符切块）——保证「整篇文档 = 唯一 chunk」，digest 可离线稳定预计算；
2. 修改语料内容后必须同步更新 `cases/*.json` 的 `contentDigest`（一致性测试会失败提示）；
3. 新增 query 时注意 BM25 为 **AND 语义**（jieba 分词后逐词 `&` 连接），query 的每个
   分词都必须出现在期望文档分词集内，一致性测试会校验（V2.12.2 起 AND 命中不足 topK 时
   运行时自动 OR 补充召回，但一致性校验仍按 AND 口径，新增 query 不依赖 OR 补充路径）。
   保险写法：query 直接从期望文档原文摘取连续片段（V2.13.0 扩容语料的验证基准）。
4. 语料规模（V2.13.0 R2）：corpus 52 篇（单段落 ≤800 字符单 chunk）、retrieval 108 条、
   answer-golden 52 条（原四类 + refusal 拒答 / distractor 干扰两类）。新增语料必须
   虚构测试数据，含真实人名/公司/内网地址一律打回（V2.13.0 R4 资产边界）。
5. embedding 供应商（V2.13.0 R2）：统一通用 OpenAI 兼容客户端；当前配置为硅基流动
   `BAAI/bge-m3`（1024 维），`document_chunk.embedding` 为 `vector(1024)` 可空。
   更换供应商仅需管理页新增 embedding 行；换维度模型需迁移列宽并清空 chunks 重灌。

## 回答质量黄金集（V2.12.0 R4）

- 黄金集 `cases/answer-golden.json`：标注格式 query + `expectPoints[{point, keywords[]}]`；
  期望要点全部从语料可推导（`AnswerGoldenConsistencyTest` 守卫：每要点至少一个 keyword
  是 referenceDoc 语料原文子串）。
- 评分规则：要点命中任一 keyword（转小写 + 去空白归一化子串）即计分；单条得分 =
  命中要点数/要点总数；门禁指标 = 全集平均要点召回 meanPointRecall。
- 入口：管理端点 `POST /api/evals/run-answer`（真实 LLM：检索注入 + AgentService.chatSimple）
  或直接向 `AnswerEvalService` 注入 stub 生成器（单测无 LLM）。
  `gewu.evals.answer-generator=stub` 可切检索回显 stub（无 LLM 环境）。
- 基线：`answer-golden-baseline.json` 的 `paths.answer` 层；阈值规则同检索门禁
  （绝对下降 > 5% 判失败）；首次运行 NO_BASELINE 不判失败，人工确认后 `updateBaseline=true`
  显式补录。LLM-as-judge 仅预留 `AnswerJudge` 接口，本版不实现。

## 新库引导：上传 → 索引 → 跑评测（T1.0）

前置：目标环境 `gewu-server` 已启动且可登录（需 ADMIN 账号）。

```powershell
# 1) 上传语料并等待索引完成（幂等：已在库的文件自动跳过）
pwsh database/evals/bootstrap_corpus.ps1 `
  -BaseUrl http://127.0.0.1:8081 `
  -Username <admin用户名> -Password <admin密码>

# 2) 首次：人工确认检索结果合理后，显式记录基线（updateBaseline=true）
curl -X POST "http://127.0.0.1:8081/api/evals/run?updateBaseline=true" \
  -H "Authorization: Bearer <token>"

# 3) 之后每次发布前：门禁比对（gatePassed=false 即回退）
curl -X POST "http://127.0.0.1:8081/api/evals/run" -H "Authorization: Bearer <token>"
```

也可以不经过 HTTP，用 test-profile runner（进程内调 Service 层，不起容器）：

```bash
# 门禁比对
GEWU_EVALS_ENABLED=true mvn -o test -Dtest=RetrievalEvalGateTest
# 首次记录基线（显式，防顺手刷基线）
GEWU_EVALS_ENABLED=true GEWU_EVALS_UPDATE_BASELINE=true mvn -o test -Dtest=RetrievalEvalGateTest
```

数据库连接经 `SPRING_DATASOURCE_URL/USERNAME/PASSWORD` 环境变量注入（默认指向
本机 15432 的 gewu 库，见 `gewu-web/src/test/resources/application-evals.yml`）。

## 基线维护纪律（T1.3）

- `baseline.json` 按检索路径分层：`vector`（向量路可用）/ `bm25-only`（向量路降级）各一份；
  门禁只与**同层**基线比对，向量服务可用性翻转不会误报；
- 某层首次运行无基线 → 门禁输出 NO_BASELINE（不判失败），人工确认后显式补录；
- 基线更新必须显式 `updateBaseline=true`（HTTP）或 `GEWU_EVALS_UPDATE_BASELINE=true`（runner），
  阈值：recall@4 相对基线下降 >5%（40 条集 ≈ 2 条）即门禁失败。
