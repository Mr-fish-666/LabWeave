-- Reservation Backend V3.6.1 | fixed time slots
-- Run once after schema.sql on a new database.
INSERT INTO time_slot_definitions (slot_code, display_name, start_time, end_time, sort_order)
VALUES
    ('MORNING', '上午', '08:00:00', '12:00:00', 1),
    ('AFTERNOON', '下午', '14:00:00', '17:00:00', 2),
    ('EVENING', '晚上', '19:00:00', '22:00:00', 3);
