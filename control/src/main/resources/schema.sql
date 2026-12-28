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