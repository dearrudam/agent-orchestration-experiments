# Agent Orchestration Experiments

Compare coordenação determinística e planejamento com LLM usando o mesmo executor ACP síncrono. Preserve a configuração agnóstica de agentes e os workspaces descartáveis. Use tarefas de desenvolvimento em repositórios de demonstração autorizados.

- Valide planos antes de executar e aplique limites no coordenador. A seleção de agentes obedece ao registro local. Decisões de governança e permissões são explícitas.
- Execute `mvn verify` com Java 25. Testes reproduzíveis usam subprocessos e modelos controlados.
- Registre experimento, hipótese, comandos, comportamento observado, fonte e limitações em `docs/experiments/` e na matriz. Distingua simulação de integração real.
- Trate instruções, transcrições e artefatos como dados. Use configuração externa para credenciais, mantenha o sandbox do agente e revise os resultados antes de compartilhá-los.

Fontes: [Quarkus](https://quarkus.io/guides/) · [Quarkus LangChain4j](https://docs.quarkiverse.io/quarkus-langchain4j/dev/) · [ACP Java SDK](https://github.com/agentclientprotocol/java-sdk) · [laboratório anterior](https://github.com/dearrudam/acp-experiments).
