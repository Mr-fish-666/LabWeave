package com.example.reservation;

import com.example.reservation.domain.TimeSlot;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TimeSlotTest {
    private final JsonMapper json = new JsonMapper();

    @ParameterizedTest
    @EnumSource(TimeSlot.class)
    void acceptsExactlyTheThreeSlotCodes(TimeSlot slot) {
        assertEquals(slot, json.readValue("\"" + slot.name() + "\"", TimeSlot.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"MORNING \"", "\" MORNING\"", "\"morning\"", "\"0\"", "0", "true", "{}", "[\"MORNING\"]"})
    void rejectsSlotCoercion(String value) {
        assertThrows(DatabindException.class, () -> json.readValue(value, TimeSlot.class));
    }
}
