-- MySQL 8.0 / V1.0 / Apply once in an empty schema selected by the caller.

SET NAMES utf8mb4;

CREATE TABLE `project` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `name` VARCHAR(160) NOT NULL,
  `owner_id` VARCHAR(40) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`owner_id`, `name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='项目';

CREATE TABLE `project_member` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `user_id` VARCHAR(40) NOT NULL,
  `role` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`project_id`, `user_id`, `role`),
  KEY `ix1` (`user_id`, `project_id`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='项目角色';

CREATE TABLE `source_version` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `version` INT UNSIGNED NOT NULL,
  `manifest` JSON NOT NULL,
  `digest` VARCHAR(64) NOT NULL,
  `parser_version` VARCHAR(64) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`project_id`, `version`),
  KEY `ix1` (`project_id`, `digest`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='资料清单';

CREATE TABLE `source_unit` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `version_id` VARCHAR(40) NOT NULL,
  `kind` VARCHAR(64) NOT NULL,
  `locator` JSON NOT NULL,
  `digest` VARCHAR(64) NOT NULL,
  `content` TEXT NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix1` (`version_id`, `kind`),
  FOREIGN KEY (`version_id`) REFERENCES `source_version` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='原文单元';

CREATE TABLE `criterion` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `unit_id` VARCHAR(40) NOT NULL,
  `code` VARCHAR(64) NOT NULL,
  `rule_text` TEXT NOT NULL,
  `expected` JSON NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`unit_id`, `code`),
  KEY `ix1` (`code`),
  FOREIGN KEY (`unit_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='验收条件';

CREATE TABLE `source_link` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `from_id` VARCHAR(40) NOT NULL,
  `to_id` VARCHAR(40) NOT NULL,
  `relation` VARCHAR(64) NOT NULL,
  `method` VARCHAR(64) NOT NULL,
  `review_state` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`from_id`, `to_id`, `relation`),
  KEY `ix1` (`to_id`, `review_state`),
  CHECK (from_id <> to_id),
  FOREIGN KEY (`from_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`to_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='关联候选';

CREATE TABLE `review_issue` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `version_id` VARCHAR(40) NOT NULL,
  `left_id` VARCHAR(40) NOT NULL,
  `right_id` VARCHAR(40) NULL,
  `kind` VARCHAR(64) NOT NULL,
  `affected` JSON NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `decision` TEXT NULL,
  `reviewer_id` VARCHAR(40) NULL,
  PRIMARY KEY (`id`),
  KEY `ix1` (`version_id`, `status`),
  FOREIGN KEY (`version_id`) REFERENCES `source_version` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`left_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`right_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='冲突与决议';

CREATE TABLE `job` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `version_id` VARCHAR(40) NOT NULL,
  `config` JSON NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `error_code` VARCHAR(64) NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix1` (`status`, `updated_at`),
  FOREIGN KEY (`version_id`) REFERENCES `source_version` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='异步规划';

CREATE TABLE `plan_version` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `job_id` VARCHAR(40) NOT NULL,
  `version` INT UNSIGNED NOT NULL,
  `revision` INT UNSIGNED NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `active_key` VARCHAR(40) NULL,
  `published_at` DATETIME(3) NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`project_id`, `version`),
  UNIQUE KEY `uk2` (`job_id`),
  UNIQUE KEY `uk3` (`active_key`),
  KEY `ix1` (`project_id`, `status`),
  CHECK ((status = 'ACTIVE' AND active_key IS NOT NULL AND active_key = project_id) OR (status <> 'ACTIVE' AND active_key IS NULL)),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`job_id`) REFERENCES `job` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='总计划';

CREATE TABLE `test_case` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `plan_id` VARCHAR(40) NOT NULL,
  `code` VARCHAR(64) NOT NULL,
  `role` VARCHAR(64) NOT NULL,
  `risk` VARCHAR(64) NOT NULL,
  `fixture` JSON NOT NULL,
  `preconditions` JSON NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`plan_id`, `code`),
  KEY `ix1` (`plan_id`, `risk`),
  FOREIGN KEY (`plan_id`) REFERENCES `plan_version` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='用例';

CREATE TABLE `criterion_case` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `criterion_id` VARCHAR(40) NOT NULL,
  `case_id` VARCHAR(40) NOT NULL,
  `valid` BOOLEAN NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`criterion_id`, `case_id`),
  KEY `ix1` (`case_id`),
  FOREIGN KEY (`criterion_id`) REFERENCES `criterion` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`case_id`) REFERENCES `test_case` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='覆盖关系';

CREATE TABLE `case_step` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `case_id` VARCHAR(40) NOT NULL,
  `step_no` INT UNSIGNED NOT NULL,
  `action` VARCHAR(64) NOT NULL,
  `params` JSON NOT NULL,
  `deps` JSON NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`case_id`, `step_no`),
  CHECK (step_no > 0),
  FOREIGN KEY (`case_id`) REFERENCES `test_case` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='动作与依赖';

CREATE TABLE `assertion` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `step_id` VARCHAR(40) NOT NULL,
  `source_id` VARCHAR(40) NOT NULL,
  `metric` VARCHAR(64) NOT NULL,
  `operator` VARCHAR(64) NOT NULL,
  `expected` JSON NOT NULL,
  `required_steps` JSON NOT NULL,
  `enabled` BOOLEAN NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix1` (`step_id`, `enabled`),
  FOREIGN KEY (`step_id`) REFERENCES `case_step` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`source_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='断言与依据';

CREATE TABLE `environment` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `name` VARCHAR(160) NOT NULL,
  `kind` VARCHAR(64) NOT NULL,
  `policy` JSON NOT NULL,
  `secret_ref` VARCHAR(160) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`project_id`, `name`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='目标登记';

CREATE TABLE `approval` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `plan_id` VARCHAR(40) NOT NULL,
  `env_id` VARCHAR(40) NOT NULL,
  `mode` VARCHAR(64) NOT NULL,
  `scope` JSON NOT NULL,
  `budget` JSON NOT NULL,
  `starts_at` DATETIME(3) NOT NULL,
  `expires_at` DATETIME(3) NOT NULL,
  `applicant_id` VARCHAR(40) NOT NULL,
  `reviewer_id` VARCHAR(40) NULL,
  `status` VARCHAR(64) NOT NULL,
  `reason` TEXT NULL,
  PRIMARY KEY (`id`),
  KEY `ix1` (`env_id`, `status`, `expires_at`),
  CHECK (expires_at > starts_at),
  CHECK (reviewer_id IS NULL OR reviewer_id <> applicant_id),
  FOREIGN KEY (`plan_id`) REFERENCES `plan_version` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`env_id`) REFERENCES `environment` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='审批单';

CREATE TABLE `test_run` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `approval_id` VARCHAR(40) NOT NULL,
  `plan_id` VARCHAR(40) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `snapshot` JSON NOT NULL,
  `revision` INT UNSIGNED NOT NULL,
  `lease_epoch` INT UNSIGNED NOT NULL,
  `lease_until` DATETIME(3) NULL,
  `stopped_at` DATETIME(3) NULL,
  `ended_at` DATETIME(3) NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`approval_id`),
  KEY `ix1` (`plan_id`, `created_at`),
  KEY `ix2` (`status`, `lease_until`),
  FOREIGN KEY (`approval_id`) REFERENCES `approval` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`plan_id`) REFERENCES `plan_version` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='执行批次';

CREATE TABLE `run_scope` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `run_id` VARCHAR(40) NOT NULL,
  `case_id` VARCHAR(40) NOT NULL,
  `decision` VARCHAR(64) NOT NULL,
  `reason` VARCHAR(64) NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`run_id`, `case_id`),
  KEY `ix1` (`run_id`, `decision`),
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`case_id`) REFERENCES `test_case` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='逐用例决策';

CREATE TABLE `run_budget` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `run_id` VARCHAR(40) NOT NULL,
  `route_key` VARCHAR(64) NOT NULL,
  `used_count` BIGINT UNSIGNED NOT NULL,
  `used_bytes` BIGINT UNSIGNED NOT NULL,
  `inflight` INT UNSIGNED NOT NULL,
  `window_at` DATETIME(3) NOT NULL,
  `window_count` INT UNSIGNED NOT NULL,
  `closed` BOOLEAN NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`run_id`, `route_key`),
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='出口计数';

CREATE TABLE `idempotency` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `actor_id` VARCHAR(40) NOT NULL,
  `operation_key` VARCHAR(160) NOT NULL,
  `request_key` VARCHAR(64) NOT NULL,
  `digest` VARCHAR(64) NOT NULL,
  `resource_id` VARCHAR(40) NOT NULL,
  `response` JSON NOT NULL,
  `expires_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`project_id`, `actor_id`, `operation_key`, `request_key`),
  KEY `ix1` (`expires_at`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='幂等请求';

CREATE TABLE `operation` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `run_id` VARCHAR(40) NOT NULL,
  `case_id` VARCHAR(40) NOT NULL,
  `step_id` VARCHAR(40) NOT NULL,
  `sample_id` VARCHAR(40) NOT NULL,
  `iteration` INT UNSIGNED NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`run_id`, `case_id`, `step_id`, `sample_id`, `iteration`),
  KEY `ix1` (`run_id`, `status`),
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`case_id`) REFERENCES `test_case` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`step_id`) REFERENCES `case_step` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='逻辑操作';

CREATE TABLE `attempt` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `op_id` VARCHAR(40) NOT NULL,
  `attempt_no` INT UNSIGNED NOT NULL,
  `event_id` VARCHAR(40) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `trace_id` VARCHAR(64) NULL,
  `started_at` DATETIME(3) NOT NULL,
  `ended_at` DATETIME(3) NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`op_id`, `attempt_no`),
  UNIQUE KEY `uk2` (`event_id`),
  KEY `ix1` (`trace_id`),
  CHECK (attempt_no > 0),
  FOREIGN KEY (`op_id`) REFERENCES `operation` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='尝试';

CREATE TABLE `request_event` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `run_id` VARCHAR(40) NOT NULL,
  `attempt_id` VARCHAR(40) NULL,
  `request_id` VARCHAR(40) NOT NULL,
  `route_key` VARCHAR(64) NOT NULL,
  `decision` VARCHAR(64) NOT NULL,
  `reason` VARCHAR(64) NULL,
  `sent_at` DATETIME(3) NULL,
  `bytes_out` BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`run_id`, `request_id`),
  KEY `ix1` (`run_id`, `sent_at`),
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`attempt_id`) REFERENCES `attempt` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='出口流水';

CREATE TABLE `assert_result` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `attempt_id` VARCHAR(40) NOT NULL,
  `assertion_id` VARCHAR(40) NOT NULL,
  `verdict` VARCHAR(64) NOT NULL,
  `actual` JSON NULL,
  `reason` VARCHAR(64) NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`attempt_id`, `assertion_id`),
  KEY `ix1` (`assertion_id`, `verdict`),
  FOREIGN KEY (`attempt_id`) REFERENCES `attempt` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`assertion_id`) REFERENCES `assertion` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='断言结果';

CREATE TABLE `evidence` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `attempt_id` VARCHAR(40) NOT NULL,
  `kind` VARCHAR(64) NOT NULL,
  `uri` VARCHAR(160) NOT NULL,
  `digest` VARCHAR(64) NOT NULL,
  `redacted` BOOLEAN NOT NULL,
  `expires_at` DATETIME(3) NOT NULL,
  `purged_at` DATETIME(3) NULL,
  PRIMARY KEY (`id`),
  KEY `ix1` (`attempt_id`, `kind`),
  KEY `ix2` (`expires_at`),
  FOREIGN KEY (`attempt_id`) REFERENCES `attempt` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='证据索引';

CREATE TABLE `metric_window` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `run_id` VARCHAR(40) NOT NULL,
  `route_key` VARCHAR(64) NOT NULL,
  `window_at` DATETIME(3) NOT NULL,
  `traffic` VARCHAR(64) NOT NULL,
  `metrics` JSON NOT NULL,
  `action` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`run_id`, `route_key`, `window_at`, `traffic`),
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='观测窗口';

CREATE TABLE `knowledge` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `entry_id` VARCHAR(40) NOT NULL,
  `revision` INT UNSIGNED NOT NULL,
  `run_id` VARCHAR(40) NOT NULL,
  `action` VARCHAR(64) NOT NULL,
  `scope` JSON NOT NULL,
  `content` JSON NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `reviewer_id` VARCHAR(40) NULL,
  `reason` TEXT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`entry_id`, `revision`),
  KEY `ix1` (`project_id`, `status`, `action`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='经验修订';

CREATE TABLE `knowledge_evidence` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `knowledge_id` VARCHAR(40) NOT NULL,
  `evidence_id` VARCHAR(40) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`knowledge_id`, `evidence_id`),
  KEY `ix1` (`evidence_id`),
  FOREIGN KEY (`knowledge_id`) REFERENCES `knowledge` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`evidence_id`) REFERENCES `evidence` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='经验依据';

CREATE TABLE `feedback` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `knowledge_id` VARCHAR(40) NOT NULL,
  `run_id` VARCHAR(40) NOT NULL,
  `actor_id` VARCHAR(40) NOT NULL,
  `adopted` BOOLEAN NOT NULL,
  `detected` BOOLEAN NULL,
  `reason` TEXT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk1` (`knowledge_id`, `run_id`, `actor_id`),
  KEY `ix1` (`run_id`),
  FOREIGN KEY (`knowledge_id`) REFERENCES `knowledge` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='采纳与检出';

CREATE TABLE `audit_event` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `actor_id` VARCHAR(40) NOT NULL,
  `action` VARCHAR(64) NOT NULL,
  `resource_id` VARCHAR(40) NOT NULL,
  `request_id` VARCHAR(40) NOT NULL,
  `detail` JSON NOT NULL,
  PRIMARY KEY (`id`),
  KEY `ix1` (`project_id`, `created_at`),
  KEY `ix2` (`resource_id`, `created_at`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='审计流水';
