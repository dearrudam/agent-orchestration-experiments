package lab.orchestration;

import com.agentclientprotocol.sdk.spec.AcpSchema.AgentMessageChunk;
import com.agentclientprotocol.sdk.spec.AcpSchema.AgentThoughtChunk;
import com.agentclientprotocol.sdk.spec.AcpSchema.AvailableCommandsUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.ConfigOptionUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.ContentBlock;
import com.agentclientprotocol.sdk.spec.AcpSchema.CurrentModeUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.SessionConfigBoolean;
import com.agentclientprotocol.sdk.spec.AcpSchema.SessionConfigSelect;
import com.agentclientprotocol.sdk.spec.AcpSchema.SessionInfoUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.SessionUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.TextContent;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCall;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallContent;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallContentBlock;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallDiff;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallLocation;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallStatus;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallTerminal;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolCallUpdateNotification;
import com.agentclientprotocol.sdk.spec.AcpSchema.ToolKind;
import com.agentclientprotocol.sdk.spec.AcpSchema.UnknownSessionConfigOption;
import com.agentclientprotocol.sdk.spec.AcpSchema.UnknownSessionUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.UnknownToolCallContent;
import com.agentclientprotocol.sdk.spec.AcpSchema.UsageUpdate;
import com.agentclientprotocol.sdk.spec.AcpSchema.UserMessageChunk;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

final class AcpEventFactory {
    private static final int MESSAGE_LIMIT = 1200;
    private static final int TOOL_TEXT_LIMIT = 500;
    private static final int RAW_LIMIT = 800;

    private AcpEventFactory() {
    }

    static AcpEvent lifecycle(String type, String sessionId, Map<String, Object> details) {
        return new AcpEvent(type, sessionId, Instant.now().toString(), details);
    }

    static AcpEvent session(String sessionId, SessionUpdate update) {
        var details = new Details();
        String type;
        if (update instanceof AgentMessageChunk chunk) {
            type = "agent_message_chunk";
            message(details, chunk.messageId(), chunk.content());
        } else if (update instanceof AgentThoughtChunk chunk) {
            type = "agent_thought_chunk";
            message(details, chunk.messageId(), chunk.content());
        } else if (update instanceof UserMessageChunk chunk) {
            type = "user_message_chunk";
            message(details, chunk.messageId(), chunk.content());
        } else if (update instanceof ToolCall call) {
            type = "tool_call";
            tool(details, call.toolCallId(), call.title(), call.name(), call.kind(), call.status(),
                    call.content(), call.locations(), call.rawInput(), call.rawOutput());
        } else if (update instanceof ToolCallUpdateNotification call) {
            type = "tool_call_update";
            tool(details, call.toolCallId(), call.title(), call.name(), call.kind(), call.status(),
                    call.content(), call.locations(), call.rawInput(), call.rawOutput());
        } else if (update instanceof UsageUpdate usage) {
            type = "usage_update";
            details.put("used", usage.used());
            details.put("size", usage.size());
            if (usage.cost() != null) {
                details.put("costAmount", usage.cost().amount());
                details.put("costCurrency", usage.cost().currency());
            }
        } else if (update instanceof ConfigOptionUpdate config) {
            type = "config_option_update";
            details.put("options", config.configOptions().stream().limit(8)
                    .map(AcpEventFactory::configOption).toList());
        } else if (update instanceof SessionInfoUpdate info) {
            type = "session_info_update";
            details.put("title", info.title());
            details.put("updatedAt", info.updatedAt());
        } else if (update instanceof CurrentModeUpdate mode) {
            type = "current_mode_update";
            details.put("mode", mode.currentModeId());
        } else if (update instanceof AvailableCommandsUpdate commands) {
            type = "available_commands_update";
            details.put("commands", commands.availableCommands().stream().limit(12)
                    .map(command -> command.name() + " — " + abbreviate(command.description(), 160)).toList());
        } else if (update instanceof com.agentclientprotocol.sdk.spec.AcpSchema.Plan plan) {
            type = "plan";
            details.put("entries", plan.entries().stream().limit(12)
                    .map(entry -> abbreviate(entry.content(), 160) + " [" + entry.status().value() + "/" + entry.priority().value() + "]")
                    .toList());
        } else if (update instanceof UnknownSessionUpdate unknown) {
            type = unknown.sessionUpdate() == null ? "unknown_session_update" : unknown.sessionUpdate();
            details.put("fields", unknown.fields().keySet());
        } else {
            type = update == null ? "unknown_session_update" : update.getClass().getSimpleName();
            if (update != null) {
                details.put("class", update.getClass().getName());
            }
        }
        return new AcpEvent(type, sessionId, Instant.now().toString(), details.build());
    }

    private static void message(Details details, String messageId, ContentBlock content) {
        details.put("messageId", messageId);
        content(details, content);
    }

    private static Map<String, Object> configOption(com.agentclientprotocol.sdk.spec.AcpSchema.SessionConfigOption option) {
        var values = new LinkedHashMap<String, Object>();
        if (option instanceof SessionConfigSelect select) {
            values.put("type", "select");
            values.put("id", select.id());
            values.put("name", select.name());
            values.put("category", select.category());
            values.put("currentValue", select.currentValue());
            if (select.description() != null) {
                values.put("description", abbreviate(select.description(), 160));
            }
            if (select.options() != null) {
                values.put("choices", select.options().allOptions().stream().limit(8)
                        .map(choice -> choice.value() + " — " + abbreviate(choice.name(), 80)).toList());
            }
        } else if (option instanceof SessionConfigBoolean bool) {
            values.put("type", "boolean");
            values.put("id", bool.id());
            values.put("name", bool.name());
            values.put("category", bool.category());
            values.put("currentValue", bool.currentValue());
            if (bool.description() != null) {
                values.put("description", abbreviate(bool.description(), 160));
            }
        } else if (option instanceof UnknownSessionConfigOption unknown) {
            values.put("type", unknown.type());
            values.put("fields", unknown.fields().keySet());
        } else if (option != null) {
            values.put("type", option.getClass().getSimpleName());
        }
        values.values().removeIf(Objects::isNull);
        return values;
    }

    private static void content(Details details, ContentBlock content) {
        if (content instanceof TextContent text) {
            details.put("contentType", "text");
            details.put("text", abbreviate(text.text(), MESSAGE_LIMIT));
        } else if (content != null) {
            details.put("contentType", content.getClass().getSimpleName());
        }
    }

    private static void tool(Details details, String id, String title, String name, ToolKind kind,
                             ToolCallStatus status, List<ToolCallContent> content,
                             List<ToolCallLocation> locations, Object rawInput, Object rawOutput) {
        details.put("toolCallId", id);
        details.put("title", title);
        details.put("name", name);
        details.put("kind", kind == null ? null : kind.value());
        details.put("status", status == null ? null : status.value());
        if (locations != null && !locations.isEmpty()) {
            details.put("locations", locations.stream().filter(Objects::nonNull).limit(8)
                    .map(location -> location.path() + (location.line() == null ? "" : ":" + location.line())).toList());
        }
        if (content != null && !content.isEmpty()) {
            details.put("content", content.stream().filter(Objects::nonNull).limit(5)
                    .map(AcpEventFactory::toolContent).filter(Objects::nonNull).toList());
        }
        details.put("rawInput", abbreviate(rawInput, RAW_LIMIT));
        details.put("rawOutput", abbreviate(rawOutput, RAW_LIMIT));
    }

    private static String toolContent(ToolCallContent item) {
        if (item instanceof ToolCallContentBlock block) {
            if (block.content() instanceof TextContent text) {
                return "content: " + abbreviate(text.text(), TOOL_TEXT_LIMIT);
            }
            return block.content() == null ? "content: vazio" : "content: " + block.content().getClass().getSimpleName();
        }
        if (item instanceof ToolCallDiff diff) {
            return "diff: " + diff.path() + " (" + length(diff.oldText()) + " → " + length(diff.newText()) + " chars)";
        }
        if (item instanceof ToolCallTerminal terminal) {
            return "terminal: " + terminal.terminalId();
        }
        if (item instanceof UnknownToolCallContent unknown) {
            return "unknown: " + unknown.type();
        }
        return item.getClass().getSimpleName();
    }

    private static int length(String text) {
        return text == null ? 0 : text.length();
    }

    private static String abbreviate(Object value, int limit) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        if (text.length() <= limit) {
            return text;
        }
        return text.substring(0, limit) + "…";
    }

    private static final class Details {
        private final Map<String, Object> values = new LinkedHashMap<>();

        void put(String key, Object value) {
            if (value != null) {
                values.put(key, value);
            }
        }

        Map<String, Object> build() {
            return values;
        }
    }
}
