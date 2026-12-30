# PostgreSQL 与本机隔离验证

本地工作台仅绑定回环地址。执行器只接受文件样例目录，不接受目标地址、上传的 JMX、任意脚本或生产凭据。正式实验另需环境授权、独立审核与原始证据复核。

## 数据库和备份

1. 安装 PostgreSQL 18 的服务端与命令行工具。把 bin 目录加入 PATH，或设置 PG_BIN。也可在忽略的 `.local/pg-bin` 中写入本机 bin 目录的绝对路径。使用普通系统账户运行。
2. 新项目直接启动 `python tools/dev.py`。启动器用 initdb、pg_ctl 创建并启动 `.local/postgres/data`，只监听 127.0.0.1 的 15432 端口，采用 SCRAM 和随机本地凭据。应用使用 realenv 库及同名非超级用户。保管整个 .local 目录，限制其他系统用户访问。工作台停止时数据库保留运行，单独停止用 `python tools/postgres.py stop`。
3. 已有 H2 的项目先停止旧工作台，确认没有排队或执行中的任务。保留原文件，把 `control/.data/realenv.mv.db` 复制为 `.local/archive-h2/realenv.mv.db`，核对两份文件的 SHA-256。使用旧版本默认空凭据的 H2 才适用。先执行 `mvn -f control/pom.xml package`，再执行 `python tools/migrate.py`，最后启动新工作台。迁移按只读方式打开副本，在单个 PostgreSQL 事务内建表、复制 18 张历史表并逐表核对数量。仅允许空目标，失败回滚。若需回退，先停止新应用、单独备份 PostgreSQL，再用旧代码和旧 H2 副本恢复。切换后的新增数据不会自动回写 H2。
4. 自管数据库需同时设置 REALENV_DB_URL、REALENV_DB_USER、REALENV_DB_PASSWORD。URL 以 jdbc:postgresql:// 开头。设置后启动器及迁移程序均使用指定目标。切勿向已有业务库导入。使用 [schema.sql](../control/src/main/resources/schema.sql) 初始化，旧 MySQL 脚本仅作历史参考。

新增 project_member 表保存项目角色。lab_approval 标记真实本机采样并存储分级方案，历史审批始终使用模拟引擎。lab_run 保存执行器归属、错误计数和结果，lab_request 的批次与序号唯一，lab_evidence 的批次与类型唯一。knowledge 与 knowledge_feedback 按项目、来源批次与版本追踪经验。

## 执行和审批

- 完成 README 的安装步骤，准备 JMeter 5.6.3 和 Chrome。启动前设置 JMETER_HOME 为含 bin/ApacheJMeter.jar 的安装目录，或把路径写入 `.local/jmeter-home`。未配置时不会启动执行器。可用 REALENV_BROWSER 指定 Playwright 浏览器通道。
- 工作台发布文件服务示例后展开执行预检，选择 JMeter 本机隔离样例，登记一次。默认只选独立只读用例，验证预览时须同时选上传和预览。提交后审核人用 `python tools/review.py <审批编号>` 核对引擎、租户、动作、参数、预算与时窗，批准后刷新并启动。单次审批只允许一个批次。浏览器与审核终端共享同一系统账号时，只能用于流程演练。
- 项目所有者 local 可向 `POST /api/v1/projects/{id}/members` 提交 `{"userId":"guest","role":"VIEWER"}`。可选的本地成员使用 REALENV_MEMBER_ID 和 REALENV_MEMBER_TOKEN 在 18080 端口以 Bearer 方式认证。VIEWER 可读获授权项目的 resources 和 knowledge，TESTER 另可导入资料。成员无权转授、执行和审批。独立 reviewer 默认有审核权，可切到 VIEWER 禁止审核，恢复时设 REVIEWER。工作台代理始终使用所有者身份。此机制限本机演示。
- A 组遇到多个明确预期，可填写理由选择其中一条。API 08 的 CONFIRM 同时提交 sourceId、expected.text 和当前 revision，仅接受草案原文候选。接口提取路径冲突需修订资料，未确认项可暂缓，独立用例可继续发布。
- 本机限额为 120 次、每秒 30 次、并发 4、请求路径及正文共 65536 字节、最多 10 次错误。字节计数不含头部。LOAD 只支持独立 GET，每批最多四阶段，每阶段 1 至 60 秒，权重按用例 ID 合计 100。工作台使用两阶段、等权分配，实际速率受等待与采样耗时影响。JMeter 进程超时 150 秒。每次准入核对授权、租约、请求序号及剩余预算。停止或租约失效后不重放写入。
- `.local/lab-monitor.json` 是合成监控输入，初次启动默认为 `{"healthy":true,"isolated":true,"backgroundRps":0}`。每次准入按批准值与 100 减 20 再减背景速率的较小值限速。背景为 40、65 时，上限 30 分别降至 30、15。监控缺失、无效、隔离失效或无余量时停止。此文件无法证明外部环境的真实负载。
- 运行中的工作台可用 `python tools/smoke.py` 验证规划发布。显式执行 `python tools/lab_smoke.py --local` 会创建新合成项目、模拟审批并启动六个本机批次，检查证据、故障场景、分级负载及经验生命周期。请留出约一分钟，不与手工批次并行。

## 证据、报告和复测

1. 在审批历史中选批次查看判定并下载 JMX、JTL、汇总 JSON。JMX 中端口和会话是运行时参数，不能直接重放。上传只使用内存样例。Playwright 在合成页面测量从样例确认到对应图片可见的时间。浏览器缺失或观测中断记为证据不足，接口断言失败和页面超时记为失败。批次完成仅表示采样结束。
2. `python planner/lab_report.py <批次> --baseline <基线批次>` 对同一计划相同 JMX 的批次重算 JTL，核对标签及指标后导出可编辑 Markdown 和 JSON。可省略基线。附加 `--ai` 才会将聚合指标、判定和最大采样间隔发送至已配置模型，可能产生费用。模型输出单独存档，失败仍保留事实报告。模型建议需手工复核、重新申请，无法直接发起负载。输出位于 `.local/reports/`。P95 使用升序第 ceil(0.95 × N) 项，吞吐量按首条开始至末条结束计算。检查长间隔、样本量及准入等待后再解读。
3. 按执行范围内的验收条件去重，至少取得一项 PASS 或 FAIL 才计入已验证。逐用例保留缺证和跳过状态。提交经验时绑定同批次证据，用 `python tools/review.py <经验编号> --project <项目编号>` 审查或停用。仅 ACTIVE 可检索和反馈。同版重跑 C 组可选择最多五条经验，建议会随候选材料传给模型，禁止敏感信息。提交和执行时均检查项目及状态，记录经验编号和修订。原计划与原始证据保留。

## 验收边界

本机样例用于演练 U01 至 U05。分级负载、模拟故障、浏览器观测与模型假设均不能替代 E1 至 E6 的正式对照实验。正式实验仍需独立复核人、冻结样本、经批准的环境与资源配置。未连接生产环境。
