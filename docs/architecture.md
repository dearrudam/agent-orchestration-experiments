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

O registro associa identificadores a perfis explícitos. O planejador recebe descrições dos agentes, devolve um objeto `Plan` e o coordenador valida grafo e agentes. O experimento com ferramenta libera uma delegação por requisição, usando uma tarefa e um agente já selecionados pelo operador. Chamadas adicionais recebem uma resposta sem disparar ACP.

O scheduler inicia tarefas quando seus predecessores terminam com sucesso. Tarefas elegíveis usam Virtual Threads, com limites por agente e globais. Cada sessão pertence a um único agente, em um workspace próprio. Os resultados predecessores seguem como texto delimitado no prompt. Quando o operador informa repositórios, a submissão atualiza um cache bare local, fixa o SHA base e materializa worktrees destacados. O resultado bem-sucedido de cada tarefa é commitado em uma referência própria da execução e dependentes recebem esses commits materializados. Tarefas sem repositório mantêm o comportamento anterior, baseado em diretório vazio e texto.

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
