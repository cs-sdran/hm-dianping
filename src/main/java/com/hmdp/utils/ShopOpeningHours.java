package com.hmdp.utils;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;

/** 根据公示营业时段判断预计到店时间。 */
public class ShopOpeningHours {

    private static final DateTimeFormatter CLOCK_TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);

    public enum Status {
        OPEN, CLOSED, UNKNOWN
    }

    public static Status evaluate(String openHours, LocalTime arrivalTime) {
        if (openHours == null || arrivalTime == null) {
            return Status.UNKNOWN;
        }

        Status result = Status.CLOSED;
        // 逐段检查整份时刻表，保留空段以识别尾随逗号等错误。
        for (String segment : openHours.split("[,，]", -1)) {
            Status segmentStatus = evaluateSegment(segment, arrivalTime);
            if (segmentStatus == Status.UNKNOWN) {
                return Status.UNKNOWN;
            }
            if (segmentStatus == Status.OPEN) {
                result = Status.OPEN;
            }
        }
        return result;
    }

    private static Status evaluateSegment(String segment, LocalTime arrivalTime) {
        String[] parts = segment.split("-", -1);
        if (parts.length != 2) {
            return Status.UNKNOWN;
        }

        try {
            LocalTime openingTime = LocalTime.parse(parts[0].trim(), CLOCK_TIME);
            boolean hasOpened = !arrivalTime.isBefore(openingTime);
            String closingText = parts[1].trim();

            // 24:00 表示当天结束，是公示时段允许的结束边界。
            if ("24:00".equals(closingText)) {
                return hasOpened ? Status.OPEN : Status.CLOSED;
            }

            LocalTime closingTime = LocalTime.parse(closingText, CLOCK_TIME);
            if (closingTime.equals(openingTime)) {
                return Status.UNKNOWN;
            }
            boolean beforeClosing = arrivalTime.isBefore(closingTime);
            if (closingTime.isBefore(openingTime)) {
                return hasOpened || beforeClosing ? Status.OPEN : Status.CLOSED;
            }
            return hasOpened && beforeClosing ? Status.OPEN : Status.CLOSED;
        } catch (DateTimeParseException exception) {
            return Status.UNKNOWN;
        }
    }
}
