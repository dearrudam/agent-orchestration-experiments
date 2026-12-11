# Viabilidade técnica

Rodada de 11 de dezembro de 2026. Java 25.0.1, Maven 3.9.11, Quarkus 3.32.3, Quarkus LangChain4j 1.7.4 (LangChain4j 1.11.0), ACP SDK 0.83.0. `mvn verify` passou com dezessete testes HTTP em Quarkus Test. O cliente usa stdio real tanto para subprocessos simulados quanto para o adaptador Codex.

| Experimento | Evidência | Limite ou próximo passo |
|---|---|---|
| 01 Delegação direta | REST → subprocesso simulado, ACP 1, sessão, evento de mensagem e arquivo `demo.txt` verificado pelo JUnit. Codex ACP 2.13.0 também negociou ACP 1 | Com estado isolado sem login, Codex devolveu ACP -32000 em `session/new`. Repetir autenticado |
| 02 Ferramenta | Modelo simulado enviou duas chamadas de `delegate`. A implementação permite uma execução por requisição e retorna ao modelo o resultado do agente | Medir seleção de ferramenta, omissão e repetição com modelo real |
| 03 Planejamento | AI Service produziu plano tipado com modelo simulado. Ciclo foi recusado. Plano válido aguardou aprovação | Testar resultado e latência do provedor real. O serviço empacotado respondeu 503 quando o modo de LLM estava desligado |
| 04 Sequência | Uma tarefa dependente aguardou o resultado de outra, recebeu contexto no prompt e parou para aprovação. Falha em um predecessor marcou o sucessor como `SKIPPED` | Transferência de contexto por texto continua limitada; handoff de arquivos usa o experimento Git |
| 05 Concorrência | Dois subprocessos simulados de agentes diferentes tiveram permissões pendentes ao mesmo tempo. O teste também verifica workspaces e sessões distintos, além de cancelamento | Medir throughput em repetição com agentes reais |
| 06 Interoperabilidade | Perfis `devin` e `codex` encadearam tarefas com subprocessos simulados. O usuário relatou sucesso do Devin no laboratório anterior | Executar a demo com Devin e Codex reais autenticados para confirmar interoperabilidade nesta POC |
| 07 Aprovações e permissões | Aprovação explícita no nível de plano e tarefa. Decisões ACP de permitir uma vez, recusar, expirar e cancelar foram exercitadas | Confirmar pedidos ACP em TTY ou no cliente REST com agentes reais e suas políticas locais |
| 08 Comparação | Os três caminhos foram exercitados pelo cenário controlado. A comparação qualitativa está em [experimentos](experiments/README.md) | Cronometrar repetições e inspecionar artefatos usando o mesmo cenário com modelo e agentes reais |

Referência anterior: [matriz ACP](https://github.com/dearrudam/acp-experiments/blob/feature/initial-acp-experiments/docs/technical-feasibility.md). O relato local de Devin no projeto anterior não cobre o orquestrador atual.

### Planejamento delegado

| Integração | Evidência | Limitação |
|---|---|---|
| Planner ACP síncrono com agente registrado | `AcpPlanningTest` usa um subprocesso controlado e exercita `/intentions` com a LLM direta desabilitada | Qualidade, aderência ao JSON e latência dependem do agente real |

### Handoff Git

| Integração | Evidência | Limitação |
|---|---|---|
| Cache bare, worktree por tarefa e commit de resultado | `LabTest#gitRepositoriesMaterializeDependencyArtifactsInDependentWorktree` cria repositório local real e verifica SHA encadeado, ref namespaced e arquivo presente no worktree dependente | Sem limpeza automática, sem política de artefatos grandes/secretos, sem teste de conflitos ou remote autenticado; commits entre repositórios diferentes não são mesclados |

### Observabilidade de sessões

| Integração | Evidência | Limitação |
|---|---|---|
| Eventos estruturados na API e JSONL no workspace | Testes verificam `type`, `sessionId`, `timestamp`, `details`, texto de mensagem, detalhes de ferramenta e `<workspace>/.orchestration/events.jsonl` | Resumo em memória limitado a 64 itens; log fica no sandbox e pode ser alterado pelo agente; payloads podem conter dados sensíveis |

### Gate de verificação e remediação

| Integração | Evidência | Limitação |
|---|---|---|
| Critérios `command` e `artifact-policy`, materialização do commit para verificação, remediação limitada e estados `INCOMPLETE`/`BLOCKED` | `LabTest#acceptanceFailureTriggersRemediationBeforeReleasingDependency`, `LabTest#exhaustedAcceptanceMarksIncompleteAndSkipsDependency` e `LabTest#rejectsInvalidAcceptanceCriteria` usam repositório local, comandos reais e agentes simulados | Ainda não há verificador `agent-review`; critérios semânticos dependem de comandos do repositório ou de futuras políticas plugáveis; tarefas sem `acceptance` preservam o comportamento antigo |
