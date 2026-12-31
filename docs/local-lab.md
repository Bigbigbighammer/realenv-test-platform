# PostgreSQL 与本机隔离验证

本地工作台仅绑定回环地址。执行器只接受文件样例动作目录，默认采用内置样例。自定义服务须由启动者显式授权。不接受上传的 JMX、任意脚本或生产凭据。正式实验另需环境授权、独立审核与原始证据复核。

## 数据库和备份

1. 安装 PostgreSQL 18 的服务端与命令行工具。把 bin 目录加入 PATH，或设置 PG_BIN。也可在忽略的 `.local/pg-bin` 中写入本机 bin 目录的绝对路径。使用普通系统账户运行。
2. 新项目直接启动 `python tools/dev.py`。启动器用 initdb、pg_ctl 创建并启动 `.local/postgres/data`，只监听 127.0.0.1 的 15432 端口，采用 SCRAM 和随机本地凭据。应用使用 realenv 库及同名非超级用户。保管整个 .local 目录，限制其他系统用户访问。工作台停止时数据库保留运行，单独停止用 `python tools/postgres.py stop`。
3. 已有 H2 的项目先停止旧工作台，确认没有排队或执行中的任务。保留原文件，把 `control/.data/realenv.mv.db` 复制为 `.local/archive-h2/realenv.mv.db`，核对两份文件的 SHA-256。使用旧版本默认空凭据的 H2 才适用。先执行 `mvn -f control/pom.xml package`，再执行 `python tools/migrate.py`，最后启动新工作台。迁移按只读方式打开副本，在单个 PostgreSQL 事务内建表、复制 18 张历史表并逐表核对数量。仅允许空目标，失败回滚。若需回退，先停止新应用、单独备份 PostgreSQL，再用旧代码和旧 H2 副本恢复。切换后的新增数据不会自动回写 H2。
4. 自管数据库需同时设置 REALENV_DB_URL、REALENV_DB_USER、REALENV_DB_PASSWORD。URL 以 jdbc:postgresql:// 开头。设置后启动器及迁移程序均使用指定目标。切勿向已有业务库导入。使用 [schema.sql](../control/src/main/resources/schema.sql) 初始化，旧 MySQL 脚本仅作历史参考。

新增 project_member 表保存项目角色。lab_approval 标记真实本机采样并存储分级方案，历史审批始终使用模拟引擎。lab_run 保存执行器归属、错误计数和结果，lab_request 的批次与序号唯一，lab_evidence 的批次与类型唯一。knowledge 与 knowledge_feedback 按项目、来源批次与版本追踪经验。

## 工作台四步流程

新建项目时一次选择产品需求、接口契约、数据模型和参考代码。每类至少一个 UTF-8 Markdown 文件，确认文件清单后选择策略。A 组本机执行。B 组只使用需求和接口，C 组使用四类资料，二者需要已配置的模型。已导入的旧版双资料仍可按 B 组重跑。

1. 点击「解析需求」逐条查看角色、操作、预期和 PRD 行号。通过「查看用例」定位到计划中的对应行。
2. 「生成测试计划」展示草案。点击待确认数字可筛选，展开用例查看执行顺序、断言与资料来源。修改依据或暂缓后再发布。
3. 「执行测试」显示审批、预算与批次状态。草案只能查看提示，发布后才可申请。
4. 「测试报告」列出所选计划的隔离批次。模拟不会产生采样。不同计划之间的对比需同项目、同环境、同动作顺序和相同预算与负载方案。

点击报告中的用例编号或标题，可返回测试计划并直接展开该用例。运行 `python tools/workflow_smoke.py --local` 可在已启动的工作台中使用 Chrome、合成项目、A 组规则和模拟审核验证四步流程，并核对下载的 JTL。该命令会在本机保留一个项目及其执行记录。

运行 `node --test web/test/*.mjs` 校验步骤状态、覆盖率及权重。用 `python tools/experiment.py --local` 在新项目演练 A 组，生成 24 条合成条件和含 12 处问题的副本。运行一个正常批次和 12 个按条件编号注入故障的批次。结果、输入、副本、自动参考答案及校验清单位于 .local/experiments。各格式名称是场景标签，文件样例使用相同的合成正文。演练只检验流程与判定，不能代替独立缺陷实例、人工标准关联表或正式的模型检出率实验。

## 执行和审批

- 完成 README 的安装步骤，准备 JMeter 5.6.3 和 Chrome。启动前设置 JMETER_HOME 为含 bin/ApacheJMeter.jar 的安装目录，或把路径写入 `.local/jmeter-home`。未配置时不会启动执行器。可用 REALENV_BROWSER 指定 Playwright 浏览器通道。
- 工作台发布文件服务示例后到「执行测试」展开手动申请与历史批次，选择已在环境配置页登记的 JMeter 本机隔离样例。默认只选独立只读用例，验证预览时须同时选上传和预览。提交后审核人用 `python tools/review.py <审批编号>` 核对引擎、租户、动作、参数、预算与时窗，批准后刷新并启动。单次审批只允许一个批次。浏览器与审核终端共享同一系统账号时，只能用于流程演练。
- 项目所有者 local 可向 `POST /api/v1/projects/{id}/members` 提交 `{"userId":"guest","role":"VIEWER"}`。可选的本地成员使用 REALENV_MEMBER_ID 和 REALENV_MEMBER_TOKEN 在 18080 端口以 Bearer 方式认证。VIEWER 可读获授权项目的 resources 和 knowledge，TESTER 另可导入资料。成员无权转授、执行和审批。独立 reviewer 默认有审核权，可切到 VIEWER 禁止审核，恢复时设 REVIEWER。工作台代理始终使用所有者身份。此机制限本机演示。
- A 组遇到多个明确预期，可填写理由选择其中一条。API 08 的 CONFIRM 同时提交 sourceId、expected.text 和当前 revision，仅接受草案原文候选。接口提取路径冲突需修订资料，未确认项可暂缓，独立用例可继续发布。
- 本机限额为 120 次、每秒 30 次、并发 4、请求路径及正文共 65536 字节、最多 10 次错误。字节计数不含头部。LOAD 只支持独立 GET，每批最多四阶段，每阶段 1 至 60 秒，权重按用例 ID 合计 100。工作台默认两阶段、等权分配，申请时可调整，实际速率受等待与采样耗时影响。JMeter 进程超时 150 秒。每次准入核对授权、租约、请求序号及剩余预算。停止或租约失效后不重放写入。
- `.local/lab-monitor.json` 是合成监控输入，初次启动默认为 `{"healthy":true,"isolated":true,"backgroundRps":0}`。每次准入按批准值与 100 减 20 再减背景速率的较小值限速。背景为 40、65 时，上限 30 分别降至 30、15。监控缺失、无效、隔离失效或无余量时停止。此文件无法证明外部环境的真实负载。
- 运行中的工作台可用 `python tools/smoke.py` 验证规划发布。显式执行 `python tools/lab_smoke.py --local` 会创建新合成项目、模拟审批并启动六个本机批次，检查证据、故障场景、分级负载及经验生命周期。请留出约一分钟，不与手工批次并行。

## 本机自动执行与项目环境

配置 JMETER_HOME 后使用 `python tools/dev.py` 启动。本机启动器仅在已配置 JMeter 时设置 REALENV_LOCAL_STAGES=true，单独启动控制服务默认禁用。数据库初始化脚本会自动新建 project_lab_default，现有项目及记录保留。左侧「环境配置」可新增本机环境、编辑参数、测试连接、删除环境、查看上限、切换项目默认 JMeter 环境。默认设置保存在 PostgreSQL。首次直跑未配置时自动创建本机隔离环境。模拟环境仅用于手动流程。

1. 在草稿或生效计划的「阶段安排」中调整功能用例分组。初始首组为第一条完整用例，其余功能用例进入第二组。有独立只读用例时追加性能阶段。分组保存在当前浏览器，执行时写入批次快照。未确认用例保留，不自动发布或改判。
2. 在「执行测试」选择环境，点击「执行第 1 阶段」运行，完成后自动打开阶段报告。核对后回到「执行测试」启动下一阶段或重跑。重跑按各阶段最新一次结果汇总，计划修订、分组、环境及配置版本、样例不一致时不会合并。最终报告只代表本机可执行范围。
3. 直跑使用固定 demo-file、回环执行器和平台预算，记录 LOCAL_STAGE 系统授权事件，不代签人工审核。普通申请与正式审核规则保持不变。使用 `python tools/workflow_smoke.py --local --automatic` 验证草稿直跑及逐阶段报告。

新增本机接口使用工作台身份。POST `/api/v1/projects/{project}/environments/{id}/default` 将同项目的 JMeter 环境设为默认。POST `/api/v1/local-stages` 需要 Idempotency-Key，请求字段为 planId、mode、stage 和仅 LOAD 必需的 load。stage 含 revision、按用例 ID 划分的 groups 二维数组与从 0 开始的 index。性能测试的 index 等于功能组数。返回 runId、approvalId。同计划运行中不可再次直跑。脚本预览可用 stage 替代 routes。

## 自定义隔离服务

环境配置支持内置样例、HTTP 和 HTTPS。协议与主机、端口分开填写。在启动工作台前将允许访问的完整来源设置到服务端 REALENV_LAB_TARGETS，使用英文逗号分隔，包含显式端口，不含路径。只指定你控制的隔离服务。认证引用的变量名必须以 REALENV_AUTH_ 开头。Bearer 和 X-API-Key 的值为令牌原文，Basic 为用户名、冒号与密码。非回环认证只允许 HTTPS。普通请求头和变量以明文保存在配置与快照中，只填写非敏感内容。基础路径和请求头可以使用 `${TEAM}` 一类变量引用。

以下命令只为本机隔离验证生成一次性凭据。先停掉旧工作台，再在配置好 JMETER_HOME 和 PostgreSQL 的 PowerShell 中运行。

```powershell
$env:REALENV_LAB_TARGETS = 'http://127.0.0.1:19091'
$env:REALENV_AUTH_SMOKE = [guid]::NewGuid().ToString()
.venv/Scripts/python.exe tools/dev.py
```

另开终端执行 `.venv/Scripts/python.exe tools/environment_smoke.py --local`。脚本临时监听 127.0.0.1:19091，验证新增、编辑、带认证的 HEAD、选择非默认环境、JMX 一致性、用例请求、删除和历史报告。结束后关闭样例服务，正常启动工作台时清除演练的授权和密钥。

- 连接测试向配置的基础路径发 HEAD，超时 3 秒，不跟随重定向。只有 2xx 记为连接通过。内置样例会临时创建回环服务。连接成功不代表业务接口正确。
- 执行页选择只影响新批次。JMeter 使用运行时属性装载请求头，经回环网关校验会话、动作、预算后转发。凭据引用保留在快照中，解析后的凭据只进入内存和单批次临时 properties 文件，临时目录随批次退出清理。JMX 不能独立重放。自定义服务使用文件样例的请求格式，上传会写入测试服务，响应需给出 data.id，预览返回 status，下载按 HTTP 状态断言。响应体上限 64 KiB。自定义服务页面可见耗时没有真实页面证据时显示证据不足。平台只清理网关数据，不删除目标服务的文件。
- 环境配置存入已有 environment.policy.target，每次编辑增加 revision。删除通过 RETIRED 保留历史外键。普通申请、执行和报告使用 scope.target 快照，环境变更后需要重新申请。无需新建数据库表。
- 项目接口前缀为 `/api/v1/projects/{project}`。POST `/targets` 新增配置，POST `/environments/{id}/edit` 更新配置，字段为 name、revision（新增填 0）、protocol、address、port、basePath、headers、variables、auth（none、basic、bearer、apiKey）、credential。POST `/environments/{id}/delete?revision=N` 删除，POST `/environments/{id}/test` 检测已保存配置。脚本预览可传 envId，阶段启动可传 envId 和 envRevision。
- 执行页从 progress 读取 startedAt、claimed、requests、在途量和预算。阶段报告按负载段、最终报告按阶段展示 P95、吞吐量、采样错误率和采样数，环形图统计有记录的非跳过用例判定。

## 手动申请与脚本

在「生成测试计划」中切换功能测试和性能测试，点击编号查看用例。功能测试按顺序执行完整场景，性能测试仅使用独立单步只读场景。可编辑 1 至 4 段负载，每段请求数为时长乘目标 RPS。浏览器按计划 ID 保存负载草稿，导出计划附带 `phases.cases` 和等权的 `phases.loadDraft`。申请时选择的范围、权重和负载以审批快照为准。每种测试分别申请，写入需要显式勾选。

- `GET /api/v1/plans/{id}/phases` 返回用例目录 cases（id、steps、functional、performance）、动作权限 actions 与预算 limits。
- `POST /api/v1/plans/{id}/script` 接收 mode、routes 和可选 load。功能示例为 `{"mode":"VERIFY","routes":["GET /files/{id}/download"]}`。LOAD 必须带与审批一致的阶段、权重、隔离和停止规则。响应含 jmx 和 mapping。预览仅编译，不创建审批或执行批次。计划页仅展示模板，执行页预览按所选环境与范围生成。
- `GET /api/v1/runs/{id}/progress` 在采样完成后提供 mapping 与 phases。用 label 将 JMX 采样器和 JTL 记录关联至 caseId、接口、期望 HTTP、阶段、线程及计划偏移。并发时按标签归组，重复或缺失的采样不能形成有效阶段数据。

「测试报告」可切换阶段报告和最终报告，并导出 JSON。阶段报告对应所选批次，性能批次另列各负载段实测指标。最终报告按所选批次的计划、环境与样例，自动执行取各分组最新一批，手动申请取各适用模式最新一批。只有各必测用例均有判定、脚本和采样证据齐备、清理确认且负载段采样数相符时才生成最终结论。发现失败会保留失败结论。缺少映射的旧批次仍可查看，汇总显示草稿。未设置性能达标阈值，采样完成不代表达到生产容量要求。

用 `python tools/workflow_smoke.py --local` 在隔离工作台中验证四步流程、草稿恢复、两类 JMX 一致性、三段负载和报告导出。该演练仅审批新建的合成项目。

## 证据、报告和复测

1. 在审批历史中选批次查看判定并下载 JMX、JTL、汇总 JSON。JMX 中端口和会话是运行时参数，不能直接重放。上传只使用内存样例。Playwright 在合成页面测量从样例确认到对应图片可见的时间。浏览器缺失或观测中断记为证据不足，接口断言失败和页面超时记为失败。批次完成仅表示采样结束。
2. `python planner/lab_report.py <批次> --baseline <基线批次>` 对同一计划相同 JMX 的批次重算 JTL，核对标签及指标后导出可编辑 Markdown 和 JSON。可省略基线。附加 `--ai` 才会将聚合指标、判定和最大采样间隔发送至已配置模型，可能产生费用。模型输出单独存档，失败仍保留事实报告。模型建议需手工复核、重新申请，无法直接发起负载。输出位于 `.local/reports/`。P95 使用升序第 ceil(0.95 × N) 项，吞吐量按首条开始至末条结束计算。检查长间隔、样本量及准入等待后再解读。
3. 按执行范围内的验收条件去重，至少取得一项 PASS 或 FAIL 才计入已验证。逐用例保留缺证和跳过状态。提交经验时绑定同批次证据，用 `python tools/review.py <经验编号> --project <项目编号>` 审查或停用。仅 ACTIVE 可检索和反馈。同版重跑 C 组可选择最多五条经验，建议会随候选材料传给模型，禁止敏感信息。提交和执行时均检查项目及状态，记录经验编号和修订。原计划与原始证据保留。

## 验收边界

本机样例用于演练 U01 至 U05。分级负载、模拟故障、浏览器观测与模型假设均不能替代 E1 至 E6 的正式对照实验。正式实验仍需独立复核人、冻结样本、经批准的环境与资源配置。未连接生产环境。

## 多份接口文档与执行效果核验

新建项目或导入新版时，在「接口契约」一次选择或分次追加多份 Markdown 文件。同名文件保留先选版本，替换时先移除。四类文件合计最多 32 份，每份最多 60000 字节。使用相同的验收编号（如 `## AC-07`）关联分散在不同文件中的请求。在解析需求和测试计划中展开文件查看来源行、关联用例和跨文件重复的请求。相同方法和路径仅提示复用，不代表冲突。当前浏览器没有导入清单时，只列出用例实际引用的文件。

在「生成测试计划 → 执行效果核验」选择用例，按需勾选前端显示、后端日志和数据库状态，填写预期并保存。只填写脱敏描述，避免凭据、原始日志与 SQL。条件按计划保存在当前浏览器，启动时按批次固定。修改条件只影响后续批次。导出计划和报告会包含相应配置或证据摘要。换浏览器或清除存储后，原批次仅显示原始判定与已有观测。

阶段报告和汇总按来源展示已判定项数、预期和实际。已有页面可见耗时独立展示，不能证明自定义页面条件。新增采集未接入，勾选的条件缺少证据时显示证据不足，已确认的失败优先，跳过的用例不参与核验。必需阶段缺少证据时只导出汇总草稿。报告中的 `final` 表示服务端批次已结束，综合判定见各用例的 `verdict`，原始判定见 `originalVerdict`。

[预留接口](../contracts/evidence-preview.json) 独立描述计划条件和批次核验结果。当前页面不请求这些路由，不新增服务端采集、写库或迁移。启动隔离样例后运行 `python tools/evidence_smoke.py --local` 验证多文档、条件快照和报告。该命令会创建本机样例项目并执行第一阶段。
