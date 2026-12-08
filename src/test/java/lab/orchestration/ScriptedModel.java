package lab.orchestration;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.quarkus.test.Mock;
import jakarta.enterprise.context.ApplicationScoped;

@Mock
@ApplicationScoped
public class ScriptedModel implements ChatModel {
    @Override
    public ChatResponse doChat(ChatRequest request) {
        if (!request.toolSpecifications().isEmpty()) {
            if (request.messages().getLast() instanceof ToolExecutionResultMessage) {
                return response(AiMessage.from("Resumo controlado."));
            }
            return response(AiMessage.from(
                    ToolExecutionRequest.builder().id("tool-1").name("delegate").arguments("{}").build(),
                    ToolExecutionRequest.builder().id("tool-2").name("delegate").arguments("{}").build()));
        }
        boolean invalid = request.messages().getLast().toString().contains("MOSTRAR_CICLO");
        String dependencies = invalid ? "[\"first\"]" : "[]";
        return response(AiMessage.from("""
                {"goal":"Demo","tasks":[{"id":"first","agentId":"devin","instruction":"WRITE_FIXTURE",
                "dependsOn":%s,"approvalRequired":false}]}""".formatted(dependencies)));
    }

    private static ChatResponse response(AiMessage message) {
        return ChatResponse.builder().aiMessage(message).build();
    }
}
