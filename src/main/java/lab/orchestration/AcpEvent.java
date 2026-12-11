package lab.orchestration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

record AcpEvent(String type, String sessionId, String timestamp, Map<String, Object> details) {
    AcpEvent {
        details = details == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }
}
