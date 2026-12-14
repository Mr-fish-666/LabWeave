-- Reservation Backend V3.6.1 | MySQL 8.4
-- Complete database schema. Select a new empty database before importing this file.
-- No historical migration scripts are required. Run database/seed.sql after import.
-- Recommended database defaults: utf8mb4 / utf8mb4_0900_ai_ci.
-- Existing table and column collations are declared below, including utf8mb4_unicode_ci for
-- user_credentials and ascii_bin for coded values.

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `booking_operation_logs` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_booking_id` bigint NOT NULL,
  `operator_user_id` bigint DEFAULT NULL,
  `subject_user_id` bigint DEFAULT NULL,
  `operation_type` varchar(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `details` json DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_booking_logs_booking_created` (`team_booking_id`,`created_at`),
  KEY `idx_booking_logs_operator_created` (`operator_user_id`,`created_at`),
  KEY `idx_booking_logs_subject_created` (`subject_user_id`,`created_at`),
  KEY `idx_booking_logs_type_created` (`operation_type`,`created_at`),
  CONSTRAINT `fk_booking_logs_booking` FOREIGN KEY (`team_booking_id`) REFERENCES `team_bookings` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_booking_logs_operator` FOREIGN KEY (`operator_user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_booking_logs_subject` FOREIGN KEY (`subject_user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `facilities` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `facility_category_id` bigint NOT NULL,
  `code` varchar(64) NOT NULL,
  `name` varchar(120) NOT NULL,
  `status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_facilities_code` (`code`),
  KEY `idx_facilities_category_status` (`facility_category_id`,`status`),
  CONSTRAINT `fk_facilities_category` FOREIGN KEY (`facility_category_id`) REFERENCES `facility_categories` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_facilities_status` CHECK ((`status` in (_gbk'ACTIVE',_gbk'DISABLED',_gbk'RETIRED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `facility_categories` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(100) NOT NULL,
  `sharing_scope` varchar(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `instrument_category_id` bigint DEFAULT NULL,
  `description` varchar(255) DEFAULT NULL,
  `status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_facility_categories_name` (`name`),
  KEY `idx_facility_categories_instrument_category` (`instrument_category_id`),
  CONSTRAINT `fk_facility_categories_instrument_category` FOREIGN KEY (`instrument_category_id`) REFERENCES `instrument_categories` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_facility_categories_scope` CHECK ((((`sharing_scope` = _gbk'GLOBAL') and (`instrument_category_id` is null)) or ((`sharing_scope` = _gbk'SAME_INSTRUMENT_CATEGORY') and (`instrument_category_id` is not null)))),
  CONSTRAINT `chk_facility_categories_status` CHECK ((`status` in (_gbk'ACTIVE',_gbk'DISABLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `facility_maintenance` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `facility_id` bigint NOT NULL,
  `reservation_date` date NOT NULL,
  `time_slot` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `maintenance_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `reason` varchar(500) DEFAULT NULL,
  `created_by` bigint NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_facility_maintenance_slot` (`facility_id`,`reservation_date`,`time_slot`),
  KEY `fk_facility_maintenance_creator` (`created_by`),
  KEY `fk_facility_maintenance_time_slot` (`time_slot`),
  CONSTRAINT `fk_facility_maintenance_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_facility_maintenance_facility` FOREIGN KEY (`facility_id`) REFERENCES `facilities` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_facility_maintenance_time_slot` FOREIGN KEY (`time_slot`) REFERENCES `time_slot_definitions` (`slot_code`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_facility_maintenance_slot_no_trailing_space` CHECK ((length(`time_slot`) = length(rtrim(`time_slot`))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `facility_slot_occupancy` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_booking_id` bigint NOT NULL,
  `allocation_id` bigint NOT NULL,
  `facility_id` bigint NOT NULL,
  `reservation_date` date NOT NULL,
  `time_slot` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `allocated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_facility_slot` (`facility_id`,`reservation_date`,`time_slot`),
  UNIQUE KEY `uk_facility_occupancy_allocation` (`allocation_id`),
  KEY `idx_facility_occupancy_booking_facility` (`team_booking_id`,`facility_id`),
  KEY `fk_facility_slot_occupancy_time_slot` (`time_slot`),
  CONSTRAINT `fk_facility_occupancy_allocation` FOREIGN KEY (`allocation_id`) REFERENCES `team_facility_allocations` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_facility_occupancy_booking` FOREIGN KEY (`team_booking_id`) REFERENCES `team_bookings` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_facility_occupancy_facility` FOREIGN KEY (`facility_id`) REFERENCES `facilities` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_facility_slot_occupancy_time_slot` FOREIGN KEY (`time_slot`) REFERENCES `time_slot_definitions` (`slot_code`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_facility_occupancy_slot` CHECK ((`time_slot` in (_ascii'MORNING',_ascii'AFTERNOON',_ascii'EVENING'))),
  CONSTRAINT `chk_facility_slot_occupancy_slot_no_trailing_space` CHECK ((length(`time_slot`) = length(rtrim(`time_slot`))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `instrument_categories` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(100) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_instrument_categories_name` (`name`),
  CONSTRAINT `chk_instrument_categories_status` CHECK ((`status` in (_gbk'ACTIVE',_gbk'DISABLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `instrument_maintenance` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `instrument_id` bigint NOT NULL,
  `reservation_date` date NOT NULL,
  `time_slot` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `maintenance_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `reason` varchar(500) DEFAULT NULL,
  `created_by` bigint NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_instrument_maintenance_slot` (`instrument_id`,`reservation_date`,`time_slot`),
  KEY `fk_instrument_maintenance_creator` (`created_by`),
  KEY `fk_instrument_maintenance_time_slot` (`time_slot`),
  CONSTRAINT `fk_instrument_maintenance_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_instrument_maintenance_instrument` FOREIGN KEY (`instrument_id`) REFERENCES `instruments` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_instrument_maintenance_time_slot` FOREIGN KEY (`time_slot`) REFERENCES `time_slot_definitions` (`slot_code`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_instrument_maintenance_slot_no_trailing_space` CHECK ((length(`time_slot`) = length(rtrim(`time_slot`))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `instrument_slot_occupancy` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_booking_id` bigint NOT NULL,
  `instrument_id` bigint NOT NULL,
  `reservation_date` date NOT NULL,
  `time_slot` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `occupied_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_instrument_slot` (`instrument_id`,`reservation_date`,`time_slot`),
  UNIQUE KEY `uk_instrument_occupancy_booking` (`team_booking_id`),
  KEY `fk_instrument_slot_occupancy_time_slot` (`time_slot`),
  CONSTRAINT `fk_instrument_occupancy_booking` FOREIGN KEY (`team_booking_id`) REFERENCES `team_bookings` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_instrument_occupancy_instrument` FOREIGN KEY (`instrument_id`) REFERENCES `instruments` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_instrument_slot_occupancy_time_slot` FOREIGN KEY (`time_slot`) REFERENCES `time_slot_definitions` (`slot_code`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_instrument_occupancy_slot` CHECK ((`time_slot` in (_ascii'MORNING',_ascii'AFTERNOON',_ascii'EVENING'))),
  CONSTRAINT `chk_instrument_slot_occupancy_slot_no_trailing_space` CHECK ((length(`time_slot`) = length(rtrim(`time_slot`))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `instruments` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `category_id` bigint NOT NULL,
  `code` varchar(64) NOT NULL,
  `name` varchar(120) NOT NULL,
  `max_capacity` int NOT NULL,
  `status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_instruments_code` (`code`),
  KEY `idx_instruments_category_status` (`category_id`,`status`),
  CONSTRAINT `fk_instruments_category` FOREIGN KEY (`category_id`) REFERENCES `instrument_categories` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_instruments_max_capacity` CHECK ((`max_capacity` > 0)),
  CONSTRAINT `chk_instruments_status` CHECK ((`status` in (_gbk'ACTIVE',_gbk'DISABLED',_gbk'RETIRED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `lab_closures` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `reservation_date` date NOT NULL,
  `time_slot` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `closure_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `reason` varchar(500) DEFAULT NULL,
  `created_by` bigint NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_lab_closures_date_slot` (`reservation_date`,`time_slot`),
  KEY `fk_lab_closures_creator` (`created_by`),
  KEY `fk_lab_closures_time_slot` (`time_slot`),
  CONSTRAINT `fk_lab_closures_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_lab_closures_time_slot` FOREIGN KEY (`time_slot`) REFERENCES `time_slot_definitions` (`slot_code`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_lab_closures_slot_no_trailing_space` CHECK ((length(`time_slot`) = length(rtrim(`time_slot`))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_bookings` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `creator_id` bigint NOT NULL,
  `instrument_id` bigint NOT NULL,
  `reservation_date` date NOT NULL,
  `time_slot` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `max_members_snapshot` int NOT NULL,
  `current_member_count` int NOT NULL DEFAULT '1',
  `join_deadline` datetime NOT NULL,
  `booking_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `join_status` varchar(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_team_bookings_creator_created` (`creator_id`,`created_at`),
  KEY `idx_team_bookings_instrument_slot_status` (`instrument_id`,`reservation_date`,`time_slot`,`booking_status`),
  KEY `idx_team_bookings_status_deadline` (`booking_status`,`join_deadline`),
  KEY `fk_team_bookings_time_slot` (`time_slot`),
  CONSTRAINT `fk_team_bookings_creator` FOREIGN KEY (`creator_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_team_bookings_instrument` FOREIGN KEY (`instrument_id`) REFERENCES `instruments` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_team_bookings_time_slot` FOREIGN KEY (`time_slot`) REFERENCES `time_slot_definitions` (`slot_code`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_team_bookings_capacity` CHECK ((`max_members_snapshot` > 0)),
  CONSTRAINT `chk_team_bookings_join_status` CHECK ((`join_status` in (_ascii'OPEN',_ascii'CLOSED'))),
  CONSTRAINT `chk_team_bookings_member_count` CHECK (((`current_member_count` >= 0) and (`current_member_count` <= `max_members_snapshot`))),
  CONSTRAINT `chk_team_bookings_slot_no_trailing_space` CHECK ((length(`time_slot`) = length(rtrim(`time_slot`)))),
  CONSTRAINT `chk_team_bookings_status` CHECK ((`booking_status` in (_ascii'FORMING',_ascii'CONFIRMED',_ascii'LOST',_ascii'EXPIRED',_ascii'CANCELLED',_ascii'COMPLETED'))),
  CONSTRAINT `chk_team_bookings_time_slot` CHECK ((`time_slot` in (_ascii'MORNING',_ascii'AFTERNOON',_ascii'EVENING')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_facility_allocations` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_facility_request_id` bigint NOT NULL,
  `team_booking_id` bigint NOT NULL,
  `facility_id` bigint NOT NULL,
  `allocation_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `allocated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `released_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_team_facility_request_facility` (`team_facility_request_id`,`facility_id`),
  KEY `fk_team_facility_allocations_facility` (`facility_id`),
  KEY `idx_team_facility_allocations_booking` (`team_booking_id`),
  CONSTRAINT `fk_team_facility_allocations_booking` FOREIGN KEY (`team_booking_id`) REFERENCES `team_bookings` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_team_facility_allocations_facility` FOREIGN KEY (`facility_id`) REFERENCES `facilities` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_team_facility_allocations_request` FOREIGN KEY (`team_facility_request_id`) REFERENCES `team_facility_requests` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_facility_requests` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_booking_id` bigint NOT NULL,
  `facility_category_id` bigint NOT NULL,
  `quantity` int NOT NULL,
  `requested_by` bigint NOT NULL,
  `request_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `requested_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_team_facility_requests_user` (`requested_by`),
  KEY `idx_team_facility_requests_booking_status` (`team_booking_id`,`request_status`),
  KEY `idx_team_facility_requests_category_status` (`facility_category_id`,`request_status`),
  CONSTRAINT `fk_team_facility_requests_booking` FOREIGN KEY (`team_booking_id`) REFERENCES `team_bookings` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_team_facility_requests_category` FOREIGN KEY (`facility_category_id`) REFERENCES `facility_categories` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_team_facility_requests_user` FOREIGN KEY (`requested_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_team_facility_requests_quantity` CHECK ((`quantity` > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `team_members` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `team_booking_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `member_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `joined_at` datetime NOT NULL,
  `left_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_team_members_team_user` (`team_booking_id`,`user_id`),
  KEY `idx_team_members_team_status` (`team_booking_id`,`member_status`),
  KEY `idx_team_members_user_status` (`user_id`,`member_status`),
  CONSTRAINT `fk_team_members_booking` FOREIGN KEY (`team_booking_id`) REFERENCES `team_bookings` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_team_members_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_team_members_status` CHECK ((`member_status` in (_gbk'ACTIVE',_gbk'LEFT',_gbk'PENDING_REVIEW')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `time_slot_definitions` (
  `slot_code` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `display_name` varchar(20) NOT NULL,
  `start_time` time NOT NULL,
  `end_time` time NOT NULL,
  `sort_order` tinyint unsigned NOT NULL,
  PRIMARY KEY (`slot_code`),
  UNIQUE KEY `uk_time_slot_definitions_order` (`sort_order`),
  UNIQUE KEY `uk_time_slot_definitions_times` (`start_time`,`end_time`),
  CONSTRAINT `chk_time_slot_definitions_fixed` CHECK ((((`slot_code` = _ascii'MORNING') and (`display_name` = _utf8mb4'上午') and (`start_time` = '08:00:00') and (`end_time` = '12:00:00') and (`sort_order` = 1)) or ((`slot_code` = _ascii'AFTERNOON') and (`display_name` = _utf8mb4'下午') and (`start_time` = '14:00:00') and (`end_time` = '17:00:00') and (`sort_order` = 2)) or ((`slot_code` = _ascii'EVENING') and (`display_name` = _utf8mb4'晚上') and (`start_time` = '19:00:00') and (`end_time` = '22:00:00') and (`sort_order` = 3)))),
  CONSTRAINT `chk_time_slot_definitions_range` CHECK ((`end_time` > `start_time`)),
  CONSTRAINT `chk_time_slot_definitions_slot_no_trailing_space` CHECK ((length(`slot_code`) = length(rtrim(`slot_code`))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `reservation_slot_locks` (
  `reservation_date` date NOT NULL,
  `time_slot` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (`reservation_date`,`time_slot`),
  KEY `idx_reservation_slot_locks_time_slot` (`time_slot`),
  CONSTRAINT `fk_reservation_slot_locks_time_slot` FOREIGN KEY (`time_slot`)
    REFERENCES `time_slot_definitions` (`slot_code`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_reservation_slot_locks_time_slot_no_trailing_space`
    CHECK (OCTET_LENGTH(`time_slot`) = OCTET_LENGTH(RTRIM(`time_slot`)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_credentials` (
  `user_id` bigint NOT NULL,
  `password_hash` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `account_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `password_changed_at` timestamp NULL DEFAULT NULL,
  PRIMARY KEY (`user_id`),
  CONSTRAINT `fk_user_credentials_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE CASCADE,
  CONSTRAINT `chk_user_credentials_status` CHECK ((`account_status` in (_utf8mb4'ACTIVE',_utf8mb4'DISABLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_permissions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `permission_type` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `permission_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
  `valid_from` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `valid_until` datetime DEFAULT NULL,
  `granted_by` bigint DEFAULT NULL,
  `granted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `revoked_by` bigint DEFAULT NULL,
  `revoked_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_permissions_user_type` (`user_id`,`permission_type`),
  KEY `fk_user_permissions_granted_by` (`granted_by`),
  KEY `fk_user_permissions_revoked_by` (`revoked_by`),
  KEY `idx_user_permissions_type_status` (`permission_type`,`permission_status`),
  CONSTRAINT `fk_user_permissions_granted_by` FOREIGN KEY (`granted_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_user_permissions_revoked_by` FOREIGN KEY (`revoked_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_user_permissions_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_user_permissions_status` CHECK ((`permission_status` in (_gbk'ACTIVE',_gbk'REVOKED'))),
  CONSTRAINT `chk_user_permissions_type` CHECK ((`permission_type` in (_gbk'EXPERIMENT',_gbk'VISIT'))),
  CONSTRAINT `chk_user_permissions_validity` CHECK (((`valid_until` is null) or (`valid_until` > `valid_from`)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_roles` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `role_code` varchar(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `role_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'ACTIVE',
  `granted_by` bigint DEFAULT NULL,
  `granted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `revoked_by` bigint DEFAULT NULL,
  `revoked_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_roles_user_code` (`user_id`,`role_code`),
  KEY `fk_user_roles_granted_by` (`granted_by`),
  KEY `fk_user_roles_revoked_by` (`revoked_by`),
  KEY `idx_user_roles_code_status` (`role_code`,`role_status`),
  CONSTRAINT `fk_user_roles_granted_by` FOREIGN KEY (`granted_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_user_roles_revoked_by` FOREIGN KEY (`revoked_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_user_roles_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_user_roles_code` CHECK ((`role_code` = _gbk'ADMIN')),
  CONSTRAINT `chk_user_roles_status` CHECK ((`role_status` in (_gbk'ACTIVE',_gbk'REVOKED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `users` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `username` varchar(50) NOT NULL,
  `email` varchar(100) DEFAULT NULL,
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_users_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `visit_attendees` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `visit_session_id` bigint NOT NULL,
  `registration_id` bigint NOT NULL,
  `attendee_user_id` bigint NOT NULL,
  `attendee_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `registered_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `active_attendee_user_id` bigint GENERATED ALWAYS AS ((case when (`attendee_status` = _ascii'CONFIRMED') then `attendee_user_id` else NULL end)) VIRTUAL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_visit_attendees_session_active_user` (`visit_session_id`,`active_attendee_user_id`),
  KEY `idx_visit_attendees_registration` (`registration_id`),
  KEY `idx_visit_attendees_user_status` (`attendee_user_id`,`attendee_status`),
  CONSTRAINT `fk_visit_attendees_registration` FOREIGN KEY (`registration_id`) REFERENCES `visit_registrations` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_visit_attendees_session` FOREIGN KEY (`visit_session_id`) REFERENCES `visit_sessions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_visit_attendees_user` FOREIGN KEY (`attendee_user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `visit_blocked_instruments` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `visit_session_id` bigint NOT NULL,
  `instrument_id` bigint NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_visit_blocked_instrument` (`visit_session_id`,`instrument_id`),
  KEY `idx_visit_blocked_instrument` (`instrument_id`),
  CONSTRAINT `fk_visit_blocked_instrument` FOREIGN KEY (`instrument_id`) REFERENCES `instruments` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_visit_blocked_session` FOREIGN KEY (`visit_session_id`) REFERENCES `visit_sessions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `visit_registrations` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `visit_session_id` bigint NOT NULL,
  `operator_user_id` bigint NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_visit_registrations_session` (`visit_session_id`,`created_at`),
  KEY `idx_visit_registrations_operator` (`operator_user_id`,`created_at`),
  CONSTRAINT `fk_visit_registrations_operator` FOREIGN KEY (`operator_user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_visit_registrations_session` FOREIGN KEY (`visit_session_id`) REFERENCES `visit_sessions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `visit_sessions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `visit_date` date NOT NULL,
  `time_slot` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `max_visitors` int NOT NULL,
  `status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_by` bigint NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `fk_visit_sessions_creator` (`created_by`),
  KEY `idx_visit_sessions_date_slot_status` (`visit_date`,`time_slot`,`status`),
  KEY `fk_visit_sessions_time_slot` (`time_slot`),
  CONSTRAINT `fk_visit_sessions_creator` FOREIGN KEY (`created_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_visit_sessions_time_slot` FOREIGN KEY (`time_slot`) REFERENCES `time_slot_definitions` (`slot_code`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `chk_visit_sessions_capacity` CHECK ((`max_visitors` > 0)),
  CONSTRAINT `chk_visit_sessions_slot_no_trailing_space` CHECK ((length(`time_slot`) = length(rtrim(`time_slot`)))),
  CONSTRAINT `chk_visit_sessions_time_slot` CHECK ((`time_slot` in (_ascii'MORNING',_ascii'AFTERNOON',_ascii'EVENING')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `visit_waitlist` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `visit_session_id` bigint NOT NULL,
  `registration_id` bigint NOT NULL,
  `attendee_user_id` bigint NOT NULL,
  `queue_position` bigint NOT NULL,
  `waitlist_status` varchar(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `queued_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `active_attendee_user_id` bigint GENERATED ALWAYS AS ((case when (`waitlist_status` = _ascii'WAITING') then `attendee_user_id` else NULL end)) VIRTUAL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_visit_waitlist_position` (`visit_session_id`,`queue_position`),
  UNIQUE KEY `uk_visit_waitlist_session_active_user` (`visit_session_id`,`active_attendee_user_id`),
  KEY `fk_visit_waitlist_registration` (`registration_id`),
  KEY `fk_visit_waitlist_user` (`attendee_user_id`),
  KEY `idx_visit_waitlist_fifo` (`visit_session_id`,`waitlist_status`,`queue_position`),
  CONSTRAINT `fk_visit_waitlist_registration` FOREIGN KEY (`registration_id`) REFERENCES `visit_registrations` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_visit_waitlist_session` FOREIGN KEY (`visit_session_id`) REFERENCES `visit_sessions` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_visit_waitlist_user` FOREIGN KEY (`attendee_user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;
