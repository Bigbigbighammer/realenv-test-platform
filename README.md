# RealEnv · 真实环境自动化测试平台

用一套 Web 项目资料生成有原文依据的测试计划。当前可在本机完成资料导入、异步规则规划、覆盖审阅、暂缓、发布和历史版本查询。此阶段不执行被测系统的操作。

## 本地运行

依赖 JDK 17、Maven 3.9、Python 3.11 和 Node.js 22.12+ 或 24。请从项目根目录执行。Windows PowerShell 下使用以下命令。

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

四类文件按 PRD、API、MODEL、CODE 分类。支持 UTF-8 Markdown，单文件最多 60,000 字节，最多 32 个文件。各文件以相同的 AC 编号标题关联。每个编号在 PRD 中只出现一次，缺少角色、操作、明确预期或接口时需人工复核。参考代码仅作文本资料。

```md
## AC-07 上传后预览
角色：上传者
操作：上传测试图片，等待预览可见
预期：上传确认后 5 秒内显示预览
```

接口文档在同名标题下按行填写方法和路径，如 `POST /files`。当前仅提供规则基线 A，无需模型密钥。

## 进程与数据

| 目录 | 职责 | 本机端口 |
| --- | --- | --- |
| web | Vue 3、Vite 工作台及本地代理 | 15173 |
| control | Spring Boot、持久化、幂等任务和计划发布 | 18080 |
| planner | FastAPI、LangGraph 编号关联与基础规则检查 | 18081 |

启动器每次生成两枚临时凭证，分别供工作台代理和内部规划调用。仅供可信本地单用户开发。不要对公网开放端口或上传含凭据、个人信息的材料。原文和计划默认保存在 `control/.data/` 下的 H2 文件中，已从 Git 排除。

使用 MySQL 时先在独立空库执行 [建表脚本](contracts/schema.mysql.sql)，会话使用 UTC。以环境变量设置 `SPRING_PROFILES_ACTIVE=mysql`、`REALENV_DB_URL`、`REALENV_DB_USER`、`REALENV_DB_PASSWORD` 后启动。H2 只包含当前阶段使用的 12 张表。MySQL 完整应用链路仍需独立验证。

## 测试

```powershell
.venv\Scripts\python.exe -m pytest planner -q
mvn.cmd -f control/pom.xml test
npm.cmd --prefix web run build
# 仅在本地测试环境运行。创建独立 Smoke 项目并连续发布两个版本。
.venv\Scripts\python.exe tools/smoke.py
```

## 实现边界

[OpenAPI](contracts/openapi.json) 描述目标系统。已接入 01、04–09、22、25、26 的基础路径。08 仅支持 DEFER，确认需先补充原文再生成。列表尚无分页，26 只列出 SOURCE、PLAN、JOB。任务执行器为单实例，重启时重新领取未完成的规划任务。

后续开发包括模型组 B/C、结构化冲突复核、真实用户与角色授权、执行审批、JMeter 与 Playwright 执行、观测报告和经验库。真实生产仅考虑授权只读验证，主动压测与隔离实验限自建环境。
