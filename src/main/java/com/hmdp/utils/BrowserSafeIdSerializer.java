package com.hmdp.utils;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;

import java.io.IOException;

/** 超过 JavaScript 安全整数范围的 ID 以字符串传输，保留完整位数。 */
public class BrowserSafeIdSerializer extends JsonSerializer<Long> {

    private static final long MAX_SAFE_INTEGER = (1L << 53) - 1;

    @Override
    public void serialize(Long value, JsonGenerator generator, SerializerProvider serializers) throws IOException {
        if (value < -MAX_SAFE_INTEGER || value > MAX_SAFE_INTEGER) {
            generator.writeString(value.toString());
        } else {
            generator.writeNumber(value);
        }
    }
}
