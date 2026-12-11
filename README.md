# Agent Orchestration Experiments

POC para comparar um coordenador determinístico com um coordenador que usa uma LLM para planejar ou decidir quando delegar. Quarkus expõe a interface HTTP. Java 25 e Virtual Threads executam tarefas independentes. O mesmo cliente síncrono do ACP Java SDK fala JSON-RPC por stdio com os agentes escolhidos.

## Executar os testes

1. Instale o JDK 25, o Maven 3.9.11 e o Git. Se houver mais de um JDK instalado, aponte `JAVA_HOME` para o JDK 25. Confirme com `java -version`, `mvn -version` e `git --version`. As saídas dos dois primeiros comandos devem indicar Java 25.
2. Para testar a versão do PR, clone a branch e entre na raiz do projeto, onde está o `pom.xml`.

   ```sh
   git clone --branch feature/initial-agent-orchestration-experiments https://github.com/dearrudam/agent-orchestration-experiments.git
   cd agent-orchestration-experiments
   ```

3. Execute a suíte e valide o build. Na primeira execução, o Maven precisa de acesso aos repositórios de dependências configurados.

   ```sh
   mvn verify
   ```

   A saída esperada inclui `Tests run: 17, Failures: 0, Errors: 0, Skipped: 0` e `BUILD SUCCESS`. Os relatórios ficam em `target/surefire-reports/` e os workspaces dos testes em `target/test-workspaces/`.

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

Envie JSON aos endpoints POST. A consulta da execução devolve o plano, tarefas, resultados, eventos, permissões pendentes e status. As respostas de submissão assíncrona contêm o ID para consulta. Os `events` da API são resumos estruturados com `type`, `sessionId`, `timestamp` e `details`; cada tarefa retém no máximo 64 em memória e informa `eventsOmitted` quando descarta itens mais novos. O histórico completo serializável fica em `<workspace>/.orchestration/events.jsonl`, uma linha JSON por evento. Mensagens e entradas/saídas brutas são resumidas na API, mas o arquivo preserva o payload ACP completo.

| Método e rota sob `/lab` | Corpo e efeito |
|---|---|
| GET `/agents` | Lista agentes configurados e limites |
| POST `/direct` | `{"agentId":"devin","instruction":"..."}`; aceita `repository` e `repositories` opcionais |
| POST `/plans` | Plano explícito com `goal`, `tasks` e `repositories` opcionais |
| POST `/intentions` | `{"intention":"..."}` e `repositories` autorizados opcionais; aguarda aprovação do plano gerado |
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

## Critérios de aceite e remediação

Tarefas podem declarar `acceptance` no plano. Esse campo é agnóstico ao domínio: ele descreve verificações operacionais do artefato, não uma política específica como SDD4J, cobertura ou contratos de API. Verificações `command` executam comandos no artefato materializado; verificações `artifact-policy` validam presença/ausência de caminhos e, opcionalmente, `git status` limpo.

```json
{
  "id":"implementation",
  "agentId":"codex",
  "repository":"demo",
  "instruction":"Implemente a mudança.",
  "dependsOn":[],
  "acceptance":{
    "maxAttempts":2,
    "checks":[
      {"type":"artifact-policy","requiredPaths":["src/main/java/demo/App.java"],"forbidPaths":[".orchestration/**"]},
      {"type":"command","command":"./mvnw test","mustPass":true,"timeoutSeconds":600}
    ]
  }
}
```

Após o turno do agente e a captura do commit, o orquestrador executa as verificações. Em tarefas com repositório, elas rodam em um worktree novo materializado a partir do commit capturado, evitando contaminação por artefatos de build no workspace de implementação. Se todas passarem, a tarefa termina `COMPLETED` e libera dependentes. Se o resultado for `NOT_CONVERGED` e houver tentativa restante, o orquestrador chama o mesmo agente com um prompt de remediação contendo os bloqueadores estruturados. Ao esgotar as tentativas, a tarefa termina `INCOMPLETE`; problemas de verificação terminam `FAILED` ou `BLOCKED`. A consulta expõe `verification.status`, `verification.attempts` e os resultados por tentativa.

`acceptance` é opcional para compatibilidade. Sem ele, o comportamento permanece o anterior: `end_turn` com sucesso significa `COMPLETED`. Por isso, planos que exigem convergência precisam declarar critérios explícitos — texto de instrução sozinho não é um gate.

Os comandos de verificação rodam com os privilégios do processo orquestrador e fora do sandbox do agente. Eles precisam ser tratados como parte confiável do plano aprovado; não cole `acceptance` de fontes não confiáveis sem revisar o comando, seus efeitos colaterais e seus timeouts.

A POC conserva estado em memória e retém até 64 execuções. Um reinício descarta esse estado. Os diretórios de execução permanecem disponíveis para inspeção. Como `events.jsonl` fica dentro do workspace, o agente pode ler, alterar ou apagar esse arquivo; ele é uma trilha de observabilidade, não uma trilha inviolável. O arquivo pode conter instruções, pensamentos, mensagens e entradas/saídas de ferramentas. Em tarefas com repositório, `.orchestration/` é excluído localmente do commit de handoff para não contaminar os artefatos. Há quatro slots globais e até quatro por agente. Sem `acceptance`, uma tarefa mantém uma única tentativa; com `acceptance`, `maxAttempts` pode chegar a cinco. Uma dependência rejeitada, incompleta, bloqueada ou com falha marca as tarefas dela dependentes como `SKIPPED`. Aprovações de governança registram estado sem abrir uma sessão ACP. Solicitações operacionais expiram e são canceladas se ficarem sem decisão. Na comparação via ferramenta, solicitações operacionais são canceladas, pois a chamada HTTP espera a conclusão.

## Repositórios e handoff Git

Os endpoints podem receber uma lista opcional `repositories`. Ela é o contexto autorizado da execução: o planejador pode referenciar os IDs, mas não escolhe as localizações. Cada item contém `id`, `location`, `ref` opcional e `description` opcional. `location` pode ser um diretório Git local ou uma URL remota acessível sem autenticação interativa. Alterações não commitadas do diretório de origem não entram na execução.

Tarefas declaram `repository` com um desses IDs. Se houver exatamente um repositório e a tarefa não declarar um, o validador associa esse repositório; com vários repositórios, a omissão é rejeitada. Quando nenhum repositório é autorizado, as tarefas continuam usando um diretório temporário vazio e recebem contexto apenas como texto.

```json
{
  "goal": "Implementar e revisar uma alteração",
  "repositories": [
    {"id":"demo","location":"/caminho/autorizado/demo","ref":"main","description":"Projeto de demonstração"}
  ],
  "tasks": [
    {"id":"implementation","agentId":"codex","repository":"demo","instruction":"Implemente a mudança.","dependsOn":[]},
    {"id":"review","agentId":"devin","repository":"demo","instruction":"Revise a mudança.","dependsOn":["implementation"],"approvalRequired":true}
  ]
}
```

Na submissão, o orquestrador cria ou atualiza um repositório `bare` sob `repository-cache/` para cada repositório usado pelo plano, faz `fetch` uma vez e resolve `ref` para um SHA fixo. Não há `pull` a cada tarefa. Para cada tarefa com repositório, ele cria um worktree destacado. Uma tarefa sem dependências começa do SHA base; uma dependente começa do commit produzido pela predecessora. Com múltiplas dependências no mesmo repositório, os commits são mesclados na ordem declarada; um conflito falha a tarefa antes de chamar o agente.

Ao terminar com `end_turn`, o orquestrador executa `git add -A` e cria um commit controlado no worktree. A referência fica em `refs/orchestration/<execução>/<repositório>/<tarefa>`. Sem alterações, a referência aponta para o SHA de entrada. O resultado JSON expõe `artifact.inputCommit`, `artifact.commit` e `artifact.ref`.

Arquivos ignorados pelo `.gitignore` não são capturados nos commits de handoff. O cache compartilha objetos Git e evita clones completos por tarefa, mas os checkouts ainda têm custo de disco. Worktrees e refs são preservados para inspeção nesta POC; não há coleta automática. O fetch acontece sincronamente na submissão e o processo usa `GIT_TERMINAL_PROMPT=0`, portanto credenciais interativas não são solicitadas. Não há push para o remoto nem transferência automática de commits entre repositórios diferentes.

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

A sessão usa um workspace dedicado e cancela pedidos de permissão. Quando a
intenção autoriza repositórios, o orquestrador materializa esses repositórios
antes do planejamento: com um repositório, o planner inicia na raiz do
worktree; com vários, o workspace contém um subworktree por ID. O SHA base é o
mesmo depois reutilizado pela execução aprovada, evitando divergência entre o
código inspecionado e o código executado. O planner é instruído a usar o
worktree somente para leitura e não deve implementar, commitar ou dar push.

O agente deve devolver um único objeto JSON no formato do plano. O coordenador
valida o grafo e aguarda aprovação antes de executar as tarefas. Para usar o
planner via ACP, `orchestration.llm-enabled` pode ficar desabilitada. Sem
`orchestration.planning-agent`, a rota usa o planner LangChain4j existente
quando a LLM do coordenador está habilitada. Turnos ACP usam
`orchestration.acp-prompt-timeout`, com padrão de 60 minutos.
