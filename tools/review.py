"""Inspect and decide a local simulation application from the reviewer's terminal."""

import argparse
import json
from pathlib import Path
from uuid import UUID

import httpx


def review(approval_id: UUID) -> None:
    token_file = Path(__file__).resolve().parents[1] / ".local" / "review.token"
    if not token_file.is_file():
        raise SystemExit("请先启动本地工作台。")
    path = f"/api/v1/approvals/{approval_id}"
    with httpx.Client(
        base_url="http://127.0.0.1:18080",
        trust_env=False,
        timeout=5,
        headers={"Authorization": "Bearer " + token_file.read_text(encoding="ascii")},
    ) as client:
        approval = client.get(path).raise_for_status().json()
        print(json.dumps(approval, ensure_ascii=False, indent=2))
        if approval["status"] != "PENDING":
            return
        print("仅模拟授权范围与预算。请逐项核对动作，尤其是上传等写入。")
        decision = input("输入 APPROVE 批准整单，REJECT 拒绝，其他输入退出 > ").strip()
        if decision not in ("APPROVE", "REJECT"):
            return
        reason = input("审核理由 > ").strip()
        if not 1 <= len(reason) <= 500:
            raise SystemExit("理由长度应为 1 至 500 字。")
        result = client.post(
            path + "/review", json={"decision": decision, "reason": reason}
        )
        print(result.raise_for_status().json()["status"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("approval_id", type=UUID)
    try:
        review(parser.parse_args().approval_id)
    except httpx.HTTPStatusError as exc:
        raise SystemExit(
            f"审核请求失败（HTTP {exc.response.status_code}），请核对审批状态。"
        ) from None
    except httpx.RequestError:
        raise SystemExit("工作台未连接或请求超时，请查询审批状态后再操作。") from None
