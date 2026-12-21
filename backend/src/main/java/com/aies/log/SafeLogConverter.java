package com.aies.log;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.pattern.CompositeConverter;

/**
 * 对控制台和文件的消息与异常栈做统一脱敏。
 * @author Codex
 */
public class SafeLogConverter extends CompositeConverter<ILoggingEvent> {
    @Override
    protected String transform(ILoggingEvent event, String text) {
        return LogSanitizer.sanitize(text);
    }
}
