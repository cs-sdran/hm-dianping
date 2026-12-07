package com.hmdp.utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShopOpeningHoursTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "10:00-22:00 | 09:59 | CLOSED",
            "10:00-22:00 | 10:00 | OPEN",
            "10:00-22:00 | 21:59:59 | OPEN",
            "10:00-22:00 | 22:00 | CLOSED",
            "10:00-02:00 | 09:59 | CLOSED",
            "10:00-02:00 | 10:00 | OPEN",
            "10:00-02:00 | 23:00 | OPEN",
            "10:00-02:00 | 00:00 | OPEN",
            "10:00-02:00 | 01:59 | OPEN",
            "10:00-02:00 | 02:00 | CLOSED",
            "10:00-00:00 | 00:00 | CLOSED",
            "00:00-24:00 | 00:00 | OPEN",
            "00:00-24:00 | 23:59:59.999999999 | OPEN",
            "18:00-24:00 | 00:00 | CLOSED",
            "18:00-24:00 | 17:59 | CLOSED",
            "18:00-24:00 | 18:00 | OPEN",
            "11:00-13:50,17:00-20:50 | 12:00 | OPEN",
            "11:00-13:50,17:00-20:50 | 13:50 | CLOSED",
            "11:00-13:50,17:00-20:50 | 17:00 | OPEN",
            "11:00-13:50,17:00-20:50 | 20:50 | CLOSED",
            "11:00 - 13:50， 17:00 - 02:00 | 01:00 | OPEN"
    })
    void evaluatesPublishedHours(String openHours, String arrivalTime, ShopOpeningHours.Status expected) {
        assertEquals(expected, ShopOpeningHours.evaluate(openHours, LocalTime.parse(arrivalTime)));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "待定", "10:00-", "10:00--22:00", "10:00-24:01", "24:00-02:00",
            "10:60-22:00", "10:00-10:00", "10:00-22:00,", "10:00-22:00,待定"})
    void returnsUnknownForInvalidPublishedHours(String openHours) {
        assertEquals(ShopOpeningHours.Status.UNKNOWN, ShopOpeningHours.evaluate(openHours, LocalTime.NOON));
    }

    @Test
    void returnsUnknownWhenArrivalTimeIsAbsent() {
        assertEquals(ShopOpeningHours.Status.UNKNOWN, ShopOpeningHours.evaluate("00:00-24:00", null));
    }
}
