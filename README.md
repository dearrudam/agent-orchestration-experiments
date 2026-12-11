# Agent Orchestration Experiments

POC para comparar um coordenador determinístico com um coordenador que usa uma LLM para planejar ou decidir quando delegar. Quarkus expõe a interface HTTP. Java 25 e Virtual Threads executam tarefas independentes. O mesmo cliente síncrono do ACP Java SDK fala JSON-RPC por stdio com os agentes escolhidos.

## Executar os testes

1. Instale o JDK 25 e o Maven 3.9.11. Se houver mais de um JDK instalado, aponte `JAVA_HOME` para o JDK 25. Confirme com `java -version` e `mvn -version`. A saída dos dois comandos deve indicar Java 25.
2. Para testar a versão do PR, clone a branch e entre na raiz do projeto, onde está o `pom.xml`.

   ```sh
   git clone --branch feature/initial-agent-orchestration-experiments https://github.com/dearrudam/agent-orchestration-experiments.git
   cd agent-orchestration-experiments
   ```

3. Execute a suíte e valide o build. Na primeira execução, o Maven precisa de acesso aos repositórios de dependências configurados.

   ```sh
   mvn verify
   ```

   A saída esperada inclui `Tests run: 8, Failures: 0, Errors: 0, Skipped: 0` e `BUILD SUCCESS`. Os relatórios ficam em `target/surefire-reports/` e os workspaces dos testes em `target/test-workspaces/`.

O Quarkus Test inicia a aplicação para os testes HTTP. O perfil da suíte configura um modelo roteirizado e agentes ACP simulados em subprocessos Java. A suíte roda sem iniciar `quarkus:dev`, instalar os CLIs do Devin e do Codex ou configurar credenciais de LLM.

Para executar somente o cenário de aprovação do plano, use:

```sh
mvn -Dtest=LabTest#validatesModelPlanAndWaitsForGovernance test
```

Para testar manualmente com agentes reais, siga as seções [Agentes e modelo](#agentes-e-modelo) e [API HTTP](#api-http).

## Executar a aplicação

Com o JDK 25 e o Maven 3.9.11, inicie a aplicação em modo de desenvolvimento. Em outro terminal, consulte os agentes configurados.

```sh
mvn quarkus:dev
curl -fsS http://127.0.0.1:8080/lab/agents
```

O BOM Quarkus 3.32.3 gerencia Quarkus REST/Jackson, Quarkus Test e JUnit 5. O BOM de LangChain4j da mesma plataforma seleciona a extensão Quarkiverse 1.7.4 e LangChain4j 1.11.0. ACP Java SDK 0.83.0 fornece `acp-core` e `acp-json-jackson2`.

## Agentes e modelo

- **Devin**. Instale o [Devin CLI](https://docs.devin.ai/pt-BR/cli), execute `devin auth login` e confira `devin auth status`. O perfil chama `devin acp`.
- **Codex**. Instale `npm install -g @agentclientprotocol/codex-acp@2.13.0`, autentique com `codex login` e use o mesmo diretório de estado no adaptador. A configuração padrão chama `codex-acp`. Para perfil com estado dedicado, inclua `CODEX_HOME` em `orchestration.agents.codex.pass-env`.
- **Outros agentes**. Defina `orchestration.agents.<id>.command`, `.arguments` (lista), `.description`, `.parallelism` e `.pass-env` (lista de nomes de variáveis). Os agentes podem ter capacidades ACP diferentes das especialidades descritas no registro. Use um executável confiável no PATH ou caminho absoluto.
- **LLM opcional**. Defina `ORCH_LLM_API_KEY`, inicie com `ORCHESTRATION_LLM_ENABLED=true` e, para escolher outro modelo, defina `ORCH_LLM_MODEL`. A integração usa o bean `ChatModel` da extensão Quarkus LangChain4j. Para um endpoint compatível, configure `quarkus.langchain4j.openai.base-url`. O coordenador determinístico funciona com o modo LLM desligado.

A aplicação escuta em loopback e foi projetada para um operador local. Cada tarefa usa um diretório novo sob `workspaces/` e o sandbox configurado no agente. O subprocesso recebe o ambiente mínimo do SDK e os nomes explicitamente repassados. O diretório de trabalho é um ponto de partida e o sandbox do agente é quem restringe o acesso do processo.

## API HTTP

Envie JSON aos endpoints POST. A consulta da execução devolve o plano, tarefas, resultados, eventos, permissões pendentes e status. As respostas de submissão assíncrona contêm o ID para consulta.

| Método e rota sob `/lab` | Corpo e efeito |
|---|---|
| GET `/agents` | Lista agentes configurados e limites |
| POST `/direct` | `{"agentId":"devin","instruction":"..."}` e inicia uma tarefa |
| POST `/plans` | Plano explícito com `goal` e `tasks` |
| POST `/intentions` | `{"intention":"..."}` e aguarda aprovação do plano gerado |
| POST `/tool-trials` | Mesmo corpo de `/direct` e responde ao finalizar a comparação via ferramenta |
| GET `/executions/{id}` | Consulta a execução |
| POST `/executions/{id}/decision` | `{"approved":true}` para aprovar ou `false` para rejeitar o plano gerado |
| POST `/executions/{id}/tasks/{task}/decision` | `{"approved":true}` ou `false` para decidir tarefa com aprovação obrigatória |
| POST `/executions/{id}/permissions/{permission}` | `{"optionId":"<id anunciado>"}` ou `{"optionId":null}` para cancelar o pedido ACP |
| POST `/executions/{id}/cancel` | Cancela a execução e sinaliza os turnos ativos |

```sh
curl -fsS http://127.0.0.1:8080/lab/plans \
  -H 'Content-Type: application/json' -d @docs/experiments/demo-plan.json
curl -fsS http://127.0.0.1:8080/lab/executions/ID
curl -fsS http://127.0.0.1:8080/lab/executions/ID/tasks/verification/decision \
  -H 'Content-Type: application/json' -d '{"approved":true}'
```

A POC conserva estado em memória e retém até 64 execuções. Um reinício descarta esse estado. Os diretórios de execução permanecem disponíveis para inspeção. Há quatro slots globais e até quatro por agente, com uma tentativa por tarefa. Uma dependência rejeitada ou com falha marca as tarefas dela dependentes como `SKIPPED`. Aprovações de governança registram estado sem abrir uma sessão ACP. Solicitações operacionais expiram e são canceladas se ficarem sem decisão. Na comparação via ferramenta, solicitações operacionais são canceladas, pois a chamada HTTP espera a conclusão.

[A arquitetura](docs/architecture.md) · [Procedimentos](docs/experiments/README.md) · [Matriz de viabilidade](docs/technical-feasibility.md)

## Planejamento via ACP

Defina `ORCHESTRATION_PLANNING_AGENT=devin` para que `POST /lab/intentions`
delegue o planejamento a uma sessão ACP síncrona do agente registrado. Por exemplo:

```bash
ORCHESTRATION_PLANNING_AGENT=devin mvn quarkus:dev
curl -sS http://localhost:8080/lab/intentions \
  -H 'Content-Type: application/json' \
  -d '{"intention":"Crie uma tarefa para escrever um README da demo"}'
```

Configure previamente o CLI e a autenticação do agente. Para selecionar um
modelo oferecido pelo Devin, configure os argumentos do agente como
`acp,--model,<modelo>`. Se usar autenticação por variável de ambiente,
inclua a variável em `orchestration.agents.devin.pass-env`.
Consulte o [comando devin acp](https://docs.devin.ai/pt-BR/cli/reference/commands#devin-acp).

A sessão usa um workspace dedicado e cancela pedidos de permissão. O agente
deve devolver um único objeto JSON no formato do plano. O coordenador valida
o grafo e aguarda aprovação antes de executar as tarefas. Para usar o planner
via ACP, `orchestration.llm-enabled` pode ficar desabilitada. Sem
`orchestration.planning-agent`, a rota usa o planner LangChain4j existente
quando a LLM do coordenador está habilitada.
