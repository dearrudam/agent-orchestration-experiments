# Arquitetura

```mermaid
flowchart TD
    User["Operador HTTP"] --> Rest["Quarkus REST"]
    Rest --> Coordinator["Orquestrador"]
    Rest --> Planner["LangChain4j AI Services"]
    Planner --> Coordinator
    Coordinator --> State["Plano e execução em memória"]
    Coordinator --> Registry["Registro de agentes"]
    Coordinator --> Git["Cache e artefatos Git"]
    Coordinator --> Acp["Cliente ACP síncrono"]
    Git --> Worktree["Worktree da tarefa"]
    Acp --> Agent["Subprocesso do agente"]
```

O registro associa identificadores a perfis explícitos. O planejador recebe descrições dos agentes, devolve um objeto `Plan` e o coordenador valida grafo e agentes. Quando repositórios são autorizados em `/intentions`, o cache Git é preparado antes do planejamento e o planner ACP recebe um worktree somente leitura por convenção operacional; o SHA resolvido nessa preparação é reutilizado na execução aprovada. O experimento com ferramenta libera uma delegação por requisição, usando uma tarefa e um agente já selecionados pelo operador. Chamadas adicionais recebem uma resposta sem disparar ACP.

O scheduler inicia tarefas quando seus predecessores terminam com sucesso. Tarefas elegíveis usam Virtual Threads, com limites por agente e globais. Cada sessão pertence a um único agente, em um workspace próprio. Updates ACP são resumidos em memória para a API e gravados em JSONL dentro do workspace; o resumo é limitado, enquanto o arquivo preserva o histórico serializável completo. Os resultados predecessores seguem como texto delimitado no prompt. Quando o operador informa repositórios, a submissão atualiza um cache bare local, fixa o SHA base e materializa worktrees destacados. O resultado bem-sucedido de cada tarefa é commitado em uma referência própria da execução e dependentes recebem esses commits materializados. Tarefas sem repositório mantêm o comportamento anterior, baseado em diretório vazio e texto.

### Gate de verificação

`Plan.Task.acceptance` é uma declaração opcional e agnóstica de critérios operacionais. Os tipos implementados são `command`, que executa um comando no artefato, e `artifact-policy`, que valida caminhos obrigatórios/proibidos e limpeza do índice Git. Políticas específicas do projeto — SDD4J, contratos OpenAPI, cobertura ou segurança — entram como comandos versionados do próprio repositório, não como conceitos do núcleo.

Quando `acceptance` existe, a transição de estado passa por `VERIFYING` após a captura do commit. Para repositórios, o commit capturado é materializado em um worktree separado e a verificação roda ali. `PASSED` leva a `COMPLETED` e libera dependentes. `NOT_CONVERGED` coloca a tarefa em `REMEDIATING` enquanto houver `maxAttempts`; o mesmo agente recebe a instrução original acrescida dos bloqueadores estruturados. Ao esgotar tentativas, o estado final é `INCOMPLETE`. `BLOCKED` e `FAILED` são terminais e também não liberam dependentes. Sem `acceptance`, preserva-se a compatibilidade: `end_turn` bem-sucedido conclui a tarefa sem gate.

```mermaid
sequenceDiagram
    participant H as Operador
    participant O as Orquestrador
    participant L as LLM
    participant A as Agente ACP
    H->>O: Intenção
    O->>L: Planejar
    L-->>O: Plano tipado
    O-->>H: Plano para revisão
    H->>O: Aprovar plano
    O->>A: Sessão e prompt
    A-->>O: Solicitação de permissão
    H->>O: Decisão operacional
    O-->>A: Resultado da decisão
    A-->>O: Resultado do turno
    H->>O: Consultar execução
```

O cliente negocia capacidades no handshake, registra o resultado e fecha sessões quando o agente anuncia suporte. Ao receber cancelamento, sinaliza o turno, libera decisões pendentes e espera o encerramento do trabalho em andamento. As aprovações entre tarefas ficam em memória e não usam subprocesso.
