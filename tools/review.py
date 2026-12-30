"""Review a scoped application or knowledge entry from the reviewer's terminal."""

import argparse
import json
from pathlib import Path
from uuid import UUID

import httpx


def review(identifier: UUID, project: UUID | None) -> None:
    token_file = Path(__file__).resolve().parents[1] / ".local" / "review.token"
    if not token_file.is_file():
        raise SystemExit("请先启动本地工作台。")
    resource = ("knowledge/" if project else "approvals/") + str(identifier)
    with httpx.Client(
        base_url="http://127.0.0.1:18080",
        trust_env=False,
        timeout=5,
        headers={"Authorization": "Bearer " + token_file.read_text(encoding="ascii")},
    ) as client:
        item = client.get("/internal/review/" + resource).raise_for_status().json()
        print(json.dumps(item, ensure_ascii=False, indent=2))
        if project and item["projectId"] != str(project):
            raise SystemExit("项目不匹配")
        if item["status"] not in ("PENDING", "CANDIDATE", "ACTIVE"):
            return
        if not project:
            print("请核对执行器和范围，JMeter 会运行本机隔离样例。")
        choices = ("DISABLE",) if item["status"] == "ACTIVE" else ("APPROVE", "REJECT")
        decision = input("输入 " + "/".join(choices) + "，其他输入退出 > ").strip()
        if decision not in choices:
            return
        reason = input("审核理由 > ").strip()
        if not 1 <= len(reason) <= 500:
            raise SystemExit("理由长度应为 1 至 500 字。")
        body = {"decision": decision, "reason": reason}
        if project:
            body["scope"] = {"projectId": str(project)}
        result = client.post("/api/v1/" + resource + "/review", json=body)
        print(result.raise_for_status().json()["status"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("identifier", type=UUID)
    parser.add_argument("--project", type=UUID, help="Review knowledge in this project")
    args = parser.parse_args()
    try:
        review(args.identifier, args.project)
    except httpx.HTTPStatusError as exc:
        raise SystemExit(
            f"审核请求失败（HTTP {exc.response.status_code}），请核对审批状态。"
        ) from None
    except httpx.RequestError:
        raise SystemExit("工作台未连接或请求超时，请查询审批状态后再操作。") from None
