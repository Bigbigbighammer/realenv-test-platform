-- H2 local profile. Production uses contracts/schema.mysql.sql.
CREATE TABLE IF NOT EXISTS `project` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `name` VARCHAR(160) NOT NULL,
  `owner_id` VARCHAR(40) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`owner_id`, `name`)
);
CREATE TABLE IF NOT EXISTS `source_version` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `version` INT NOT NULL,
  `manifest` VARCHAR(4000000) NOT NULL,
  `digest` VARCHAR(64) NOT NULL,
  `parser_version` VARCHAR(64) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`project_id`, `version`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `source_unit` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `version_id` VARCHAR(40) NOT NULL,
  `kind` VARCHAR(64) NOT NULL,
  `locator` VARCHAR(4000000) NOT NULL,
  `digest` VARCHAR(64) NOT NULL,
  `content` VARCHAR(60000) NOT NULL,
  PRIMARY KEY (`id`),
  FOREIGN KEY (`version_id`) REFERENCES `source_version` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `criterion` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `unit_id` VARCHAR(40) NOT NULL,
  `code` VARCHAR(64) NOT NULL,
  `rule_text` VARCHAR(60000) NOT NULL,
  `expected` VARCHAR(4000000) NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`unit_id`, `code`),
  FOREIGN KEY (`unit_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `review_issue` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `version_id` VARCHAR(40) NOT NULL,
  `left_id` VARCHAR(40) NOT NULL,
  `right_id` VARCHAR(40) NULL,
  `kind` VARCHAR(64) NOT NULL,
  `affected` VARCHAR(4000000) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `decision` VARCHAR(60000) NULL,
  `reviewer_id` VARCHAR(40) NULL,
  PRIMARY KEY (`id`),
  FOREIGN KEY (`version_id`) REFERENCES `source_version` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`left_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`right_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `job` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `version_id` VARCHAR(40) NOT NULL,
  `config` VARCHAR(4000000) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `error_code` VARCHAR(64) NULL,
  `updated_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  FOREIGN KEY (`version_id`) REFERENCES `source_version` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `plan_version` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `job_id` VARCHAR(40) NOT NULL,
  `version` INT NOT NULL,
  `revision` INT NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `active_key` VARCHAR(40) NULL,
  `published_at` DATETIME(3) NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`project_id`, `version`),
  UNIQUE (`job_id`),
  UNIQUE (`active_key`),
  CHECK ((status = 'ACTIVE' AND active_key IS NOT NULL AND active_key = project_id) OR (status <> 'ACTIVE' AND active_key IS NULL)),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`job_id`) REFERENCES `job` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `test_case` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `plan_id` VARCHAR(40) NOT NULL,
  `code` VARCHAR(64) NOT NULL,
  `role` VARCHAR(64) NOT NULL,
  `risk` VARCHAR(64) NOT NULL,
  `fixture` VARCHAR(4000000) NOT NULL,
  `preconditions` VARCHAR(4000000) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`plan_id`, `code`),
  FOREIGN KEY (`plan_id`) REFERENCES `plan_version` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `criterion_case` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `criterion_id` VARCHAR(40) NOT NULL,
  `case_id` VARCHAR(40) NOT NULL,
  `valid` BOOLEAN NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`criterion_id`, `case_id`),
  FOREIGN KEY (`criterion_id`) REFERENCES `criterion` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`case_id`) REFERENCES `test_case` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `case_step` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `case_id` VARCHAR(40) NOT NULL,
  `step_no` INT NOT NULL,
  `action` VARCHAR(64) NOT NULL,
  `params` VARCHAR(4000000) NOT NULL,
  `deps` VARCHAR(4000000) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`case_id`, `step_no`),
  CHECK (step_no > 0),
  FOREIGN KEY (`case_id`) REFERENCES `test_case` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `assertion` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `step_id` VARCHAR(40) NOT NULL,
  `source_id` VARCHAR(40) NOT NULL,
  `metric` VARCHAR(64) NOT NULL,
  `operator` VARCHAR(64) NOT NULL,
  `expected` VARCHAR(4000000) NOT NULL,
  `required_steps` VARCHAR(4000000) NOT NULL,
  `enabled` BOOLEAN NOT NULL,
  PRIMARY KEY (`id`),
  FOREIGN KEY (`step_id`) REFERENCES `case_step` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`source_id`) REFERENCES `source_unit` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `idempotency` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `actor_id` VARCHAR(40) NOT NULL,
  `operation_key` VARCHAR(160) NOT NULL,
  `request_key` VARCHAR(64) NOT NULL,
  `digest` VARCHAR(64) NOT NULL,
  `resource_id` VARCHAR(40) NOT NULL,
  `response` VARCHAR(4000000) NOT NULL,
  `expires_at` DATETIME(3) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`project_id`, `actor_id`, `operation_key`, `request_key`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
);
-- Local simulation. Re-running this additive migration preserves planning data.
CREATE TABLE IF NOT EXISTS `environment` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `name` VARCHAR(160) NOT NULL,
  `kind` VARCHAR(64) NOT NULL,
  `policy` VARCHAR(4000000) NOT NULL,
  `secret_ref` VARCHAR(160) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`project_id`, `name`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `approval` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `plan_id` VARCHAR(40) NOT NULL,
  `env_id` VARCHAR(40) NOT NULL,
  `mode` VARCHAR(64) NOT NULL,
  `scope` VARCHAR(4000000) NOT NULL,
  `budget` VARCHAR(4000000) NOT NULL,
  `starts_at` DATETIME(3) NOT NULL,
  `expires_at` DATETIME(3) NOT NULL,
  `applicant_id` VARCHAR(40) NOT NULL,
  `reviewer_id` VARCHAR(40) NULL,
  `status` VARCHAR(64) NOT NULL,
  `reason` TEXT NULL,
  PRIMARY KEY (`id`),
  CHECK (expires_at > starts_at),
  CHECK (reviewer_id IS NULL OR reviewer_id <> applicant_id),
  FOREIGN KEY (`plan_id`) REFERENCES `plan_version` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`env_id`) REFERENCES `environment` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `test_run` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `approval_id` VARCHAR(40) NOT NULL,
  `plan_id` VARCHAR(40) NOT NULL,
  `status` VARCHAR(64) NOT NULL,
  `snapshot` VARCHAR(4000000) NOT NULL,
  `revision` INT NOT NULL,
  `lease_epoch` INT NOT NULL,
  `lease_until` DATETIME(3) NULL,
  `stopped_at` DATETIME(3) NULL,
  `ended_at` DATETIME(3) NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`approval_id`),
  FOREIGN KEY (`approval_id`) REFERENCES `approval` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`plan_id`) REFERENCES `plan_version` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `run_scope` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `run_id` VARCHAR(40) NOT NULL,
  `case_id` VARCHAR(40) NOT NULL,
  `decision` VARCHAR(64) NOT NULL,
  `reason` VARCHAR(64) NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`run_id`, `case_id`),
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT,
  FOREIGN KEY (`case_id`) REFERENCES `test_case` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `run_budget` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `run_id` VARCHAR(40) NOT NULL,
  `route_key` VARCHAR(64) NOT NULL,
  `used_count` BIGINT NOT NULL,
  `used_bytes` BIGINT NOT NULL,
  `inflight` INT NOT NULL,
  `window_at` DATETIME(3) NOT NULL,
  `window_count` INT NOT NULL,
  `closed` BOOLEAN NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE (`run_id`, `route_key`),
  FOREIGN KEY (`run_id`) REFERENCES `test_run` (`id`) ON DELETE RESTRICT
);
CREATE TABLE IF NOT EXISTS `audit_event` (
  `id` VARCHAR(40) NOT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `project_id` VARCHAR(40) NOT NULL,
  `actor_id` VARCHAR(40) NOT NULL,
  `action` VARCHAR(64) NOT NULL,
  `resource_id` VARCHAR(40) NOT NULL,
  `request_id` VARCHAR(40) NOT NULL,
  `detail` VARCHAR(4000000) NOT NULL,
  PRIMARY KEY (`id`),
  FOREIGN KEY (`project_id`) REFERENCES `project` (`id`) ON DELETE RESTRICT
);
