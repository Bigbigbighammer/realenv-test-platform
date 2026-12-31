# RealEnv · 真实环境自动化测试平台

用一套 Web 项目资料生成有原文依据的测试计划。当前可在本机完成资料导入、异步 A/B/C 规划、结构化用例生成与导出、覆盖审阅、暂缓、发布和历史版本查询。已支持在本机文件样例中使用 JMeter 和 Playwright 采样、比对报告与复用已审核经验。

## 本地运行

依赖 JDK 17、Maven 3.9、Python 3.11、PostgreSQL 18 和 Node.js 22.12+ 或 24。启动前将 PostgreSQL 的 bin 加入 PATH 或设置 PG_BIN。已有 H2 数据请先按[迁移与隔离验证指南](docs/local-lab.md)备份并迁移。请从项目根目录执行。Windows PowerShell 下使用以下命令。

```powershell
python -m venv .venv
.venv\Scripts\python.exe -m pip install -r planner/requirements.txt
npm.cmd --prefix web ci
mvn.cmd -f control/pom.xml package
.venv\Scripts\python.exe tools/dev.py
```

macOS 或 Linux 下可执行以下命令。

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -r planner/requirements.txt
npm --prefix web ci
mvn -f control/pom.xml package
.venv/bin/python tools/dev.py
```

看到 Ready 后打开 [本地工作台](http://127.0.0.1:15173)。按 Ctrl+C 或在另一个终端用同一 Python 运行 `tools/dev.py --stop`。修改 Java 源码后重新打包再启动。

## 先跑一份计划

1. 在空工作台点击“试用文件服务示例”。已有项目时可点左侧加号，选择 [samples](samples/) 下的四份文件。
2. 展开 AC-07，核对预览时限、上传接口和文件位置。AC-08 的 GET 请求仍需复核副作用。
3. AC-09 只有长度边界，没有超长时的处置规则。填写理由后暂缓该项，另外两项有效，覆盖率为 2/3。
4. 发布计划。将原 PRD 的“待确认”改成已确定的规则后，导入同名项目生成新版。发布新版时旧版自动归档。

### 输入格式

文件按 PRD、API、MODEL、CODE 分类。新建项目和导入新版时必须提供 PRD 和 API。MODEL 和 CODE 均可独立选填。详见[四步流程](docs/local-lab.md)。支持 UTF-8 Markdown，最多 32 个文件。工作台可导入单份最大 32 MB 的[含图片 PRD](docs/local-lab.md)，浏览器移除内嵌 Base64 图片数据，保留图片说明。每份上传正文最多 60,000 字节。各文件以相同的 AC 编号标题关联。每个编号在 PRD 中只出现一次。标题有操作字段但无编号时生成版本内的 AUTO 编号。缺少角色、操作、明确预期或接口时需人工复核。参考代码仅作文本资料。

```md
## AC-07 上传后预览
角色：上传者
操作：上传测试图片，等待预览可见
预期：上传确认后 5 秒内显示预览
```

接口文档在同名标题下按行填写方法和路径，如 `POST /files`。如果后续步骤要引用前一步响应，可在对应接口下一行写 `提取：id=$.data.id`。只有契约明确声明了提取规则、后续路径包含 `{id}` 且有对应前序依赖时，规划器才绑定真实参数来源。

## B/C 组智能规划

| 策略 | 规划输入 | 用途 |
| --- | --- | --- |
| A | 已提供的资料，本机按编号匹配 | 无需密钥的规则基线 |
| B | PRD、API | 同一模型仅查看需求和契约 |
| C | PRD、API，可选 MODEL 和 CODE | 补充状态、字段限制和参考代码线索 |

默认模型为 `deepseek-flash`，服务端从环境变量 `DEEPSEEK_API_KEY` 读取凭据。可参考 [DeepSeek 接口示例](https://api-docs.deepseek.com/) 和 [JSON 输出说明](https://api-docs.deepseek.com/guides/json_mode)。启动前配置环境变量，变更后重启。程序不自动加载 .env 文件。

兼容其他 Chat Completions 服务时，设置 `REALENV_LLM_BASE_URL`（不含 /chat/completions）、`REALENV_LLM_MODEL` 和 `REALENV_LLM_API_KEY`。服务需支持 JSON 对象输出。仅回环地址允许 HTTP 及无密钥。自定义地址不会继承 DeepSeek 专用密钥。

1. 工作台自动调用大模型分析本版全部文档正文，生成需求、测试用例、接口映射和补充核验条件，无需选组。缺少接口依据时可查看手工步骤。实验策略仅在后端保留兼容。
2. 展开用例核对前置条件、参数、步骤依赖、预期、原文行号和语义匹配理由。导出 JSON 包含原文片段，请按项目权限保管。
3. 多个场景可归属同一条验收条件，覆盖率按条件去重。无明确预期的用例等待人工处理。生成的 HTTP 步骤是待审核的声明式计划，当前不会请求被测应用。业务文本断言需人工复核。
4. 若个别验收条件的引用或步骤依赖无效，丢弃该条模型输出，只保留原需求供复核。全部引用校验失败、返回结构不符或验收条件有遗漏时，整个任务失败。

**数据边界**　工作台生成计划会将本版全部文档正文按批次发送至配置的模型服务，实测完成后还会发送汇总指标与判定计数以生成报告建议，可能产生费用。先脱敏并确认材料可以发送给服务商。内置常见凭据检测只作辅助。B 在 Java 服务和 Python 规划器分别过滤资料类型。模型输出通过结构与来源校验后入库，失败不会自动切换为 A。

**资源边界**　每个智能规划任务最多 24 条验收条件，每批最多 6 条、4 万字符，每条最多 3 个场景、每个场景最多 8 步。单任务最多 4 次模型请求，失败不盲目重试。候选截取会影响召回，语义关联和场景仍须人工审阅。

## 发布后的本地模拟预检

1. 发布文件服务示例。点击生效版本的「执行测试」，在「执行预检」中登记文件服务模拟环境。工作台只预选能独立完成的模拟只读用例。申请上传后预览时，同时选择上传和预览两项。
2. 核对动作和请求上限后提交。页面默认申请 10 分钟的有效期。请审核人在项目根目录使用虚拟环境的 Python 运行页面显示的 `python tools/review.py <审批编号>`，逐项核对快照，输入 `APPROVE` 或 `REJECT` 及理由。网页凭据不能审批，终端凭据仅能查看和处理审批。
3. 获批后点击「启动批次」，核对已计数次数。运行中可填写理由并中止。每张审批单只允许启动一次，重复中止返回当前状态。可从审批记录切换查看历史批次。归档计划不能新申请或启动。

本节适用于 `SIM` 环境的 `file-demo-v1` 模拟器和 `VERIFY` 模式。动作目录、演示账号、租户和样本由服务端固定。A 组按用例关联路由模拟，B/C 组按步骤顺序模拟。只纳入完整且有效的用例。所有操作均写入本机数据库，不访问目标、不执行脚本，模拟完成不代表业务断言通过。

单批最多 32 次，串行且每秒至多一次。字节预算按动作字符串的 UTF-8 长度累加，最多 4096 字节，不代表真实网络流量。单实例每次模拟前重新检查授权、快照、计划状态、预算和 15 秒租约。首个错误或租约过期即停止。批次状态、用例范围、计数和审计记录持久化，重新开始须再次审批。

## 进程与数据

| 目录 | 职责 | 本机端口 |
| --- | --- | --- |
| web | Vue 3、Vite 工作台及本地代理 | 15173 |
| control | Spring Boot、持久化、幂等任务和计划发布 | 18080 |
| planner | FastAPI、LangGraph 候选检索、语义规划与用例校验 | 18081 |

启动器每次为工作台、内部规划、执行器和审核端生成独立的临时凭证。终端审核凭据位于 Git 忽略的 `.local/review.token`，正常退出时清除。能读取该文件的本机用户可以扮演审核人，仅供受信任的本地模拟，不能证明两人独立审批。不要对公网开放端口或上传含凭据、个人信息的材料。原文、计划、审核和证据默认保存在项目专用 PostgreSQL 实例中，数据与本地凭据均从 Git 排除。

## 隔离执行、报告与经验复用

项目实例只监听 127.0.0.1 的 15432 端口。设置 JMETER_HOME 后启动工作台，在执行预检选择 JMeter 本机隔离样例，可进行功能验证和只读分级负载。查看[配置、迁移、权限及测试命令](docs/local-lab.md)。旧审批继续使用本地模拟。

工作台支持逐条判定、批次对比、原始证据下载和经验审核。通过 `python planner/lab_report.py <批次编号>` 导出复核草稿，追加 `--ai` 可请求模型分析。只在本机隔离样例上执行，正式实验另行复核。

## 测试

```powershell
.venv\Scripts\python.exe -m pytest planner -q
mvn.cmd -f control/pom.xml test
npm.cmd --prefix web run build
# 仅在本地测试环境运行。创建独立 Smoke 项目并连续发布两个版本。
.venv\Scripts\python.exe tools/smoke.py
```

## 实现边界

[OpenAPI](contracts/openapi.json) 描述目标系统。01–26 均有本机实现。02 限本机角色，08 支持暂缓或确认 A 组原文预期候选，执行限本机模拟及隔离样例。列表尚无分页，26 可列出 SOURCE、PLAN、JOB、ENV、APPROVAL 和 RUN。重启时仅自动恢复未完成的 A 组规划任务。执行中的模型任务会标记为中断，避免重复计费。

生产身份接入及真实环境的验证尚待独立实施。真实生产仅考虑授权只读验证，主动压测与隔离实验限自建环境。

## 维护与验证

- `planner/documents.py` 建立本地资料索引，`domain.py` 定义严格输出结构，`provider.py` 负责模型协议，`generation.py` 从可信原文还原路由、绑定与断言。变更提示词时同步更新 PROMPT_VERSION。
- 开发前阅读 [AGENTS.md](AGENTS.md)。Java 控制器负责 HTTP 映射、请求解析和响应适配。项目与资料导入由 `ProjectService` 处理，任务提交和幂等校验由 `PlanningJobService` 处理，计划查询、暂缓和发布由 `PlanService` 处理。
- `PlanningWorker` 在写入事务外调用规划服务。`PlanWriter` 只接受运行中且归属匹配的任务，在同一事务内更新任务状态并保存计划、用例、步骤、断言和覆盖关系。暂缓与发布要求提交当前草案的正整数 revision。
- `web/src/planning.js` 负责异步规划和错误映射。步骤与来源展示分为独立组件。
- Python 使用 Ruff（CI 固定 0.17.8）执行 `ruff check planner`、`ruff format --check planner`。Java 使用 google-java-format 1.25.2。前端用 `npm --prefix web run format:check`，修复用 `npm --prefix web run format`。
- 默认测试使用离线模拟响应与规则组，不依赖云端凭据。若已配置服务，可在独立的本地开发环境用虚拟环境中的 Python 执行 `tools/llm_smoke.py --live`。它创建测试项目，移除部分资料编号并运行 B/C 两次真实模型请求。生成结果可能波动，测试只验证预设样本的关键性质。
