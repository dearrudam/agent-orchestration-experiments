# Experimentos

Use os [endpoints e perfis](../../README.md) e consulte a [matriz](../technical-feasibility.md) para distinguir evidência controlada e real.

| Nº | Hipótese e procedimento | Resultado esperado |
|---|---|---|
| 01 | Envie uma instrução curta para `/direct` e consulte o ID | ACP inicializa, abre sessão e devolve texto e eventos |
| 02 | Ative a LLM e envie a mesma instrução para `/tool-trials` | O modelo escolhe a ferramenta. Uma repetição não inicia novo subprocesso |
| 03 | Envie uma intenção para `/intentions`. Revise antes de aprovar | Plano tipado aguarda decisão. Ciclos e agentes desconhecidos são rejeitados |
| 04 | Submeta `demo-plan.json` em `/plans` | Resultados predecessores entram no prompt seguinte. Erros bloqueiam seus dependentes |
| 05 | Submeta um plano com duas tarefas sem dependências e agentes diferentes | Os turnos podem se sobrepor. Compare IDs de sessão, diretórios e limites |
| 06 | Use o plano demo com perfis reais Devin e Codex | Compare o conteúdo transferido e os stop reasons, inspecione arquivos e rode os testes |
| 07 | Aprove a verificação da demo. Quando o agente pedir uma permissão, responda na rota operacional | A aprovação de negócio inicia a tarefa. A permissão operacional fica limitada ao turno e expira |
| 08 | Compare a mesma tarefa de normalização de nomes nos três modos | Compare chamadas do coordenador, latência, resultados, falhas e aprovação |

Para o 08, comece com a mesma afirmação de objetivo e a mesma tarefa simples. Use um plano explícito com uma tarefa, a mesma intenção para gerar um plano e o mesmo agente/instrução no ensaio por ferramenta. Verifique arquivos e testes no diretório retornado. A validação usa evidências produzidas no workspace, como o teste controlado que lê `demo.txt` e compara seus bytes ao conteúdo esperado.

## Comparação

| Aspecto | Determinístico | Planejamento com LLM | LLM com ferramenta |
|---|---|---|---|
| Entrada | Tarefas e dependências explícitas | Intenção | Tarefa pré-selecionada e autorizada |
| Chamadas à LLM do coordenador | Zero | Uma geração de plano no caso normal | Uma decisão e uma síntese no caso controlado |
| Previsibilidade | Grafo fornecido pelo operador | Grafo sujeito a validação e aprovação | O modelo decide se invoca a ferramenta |
| Latência | Turnos do agente | Planejamento, espera pela revisão e turnos | Geração, turno e síntese no mesmo pedido |
| Falhas próprias | Validação do grafo e execução | Também parsing do plano e agente inválido | Também omissão, repetição ou seleção inválida de ferramenta |
| Controle humano | Aprovação opcional por tarefa | Aprovação do plano e opcional por tarefa | Autorização na submissão; permissão operacional cancelada |
| Reprodutibilidade | Forte se o plano for versionado | Preserve a versão do modelo e o plano aprovado | Preserve a tarefa, a decisão e o resultado da ferramenta |

A LLM pode ajudar quando a equipe recebe intenções pouco estruturadas e precisa decompor tarefas ou escolher especialidades. Um fluxo recorrente, com grafo conhecido, já pode operar de modo determinístico. A comparação de qualidade e latência com modelos e agentes reais depende de medições repetidas.

## 09 · Planejamento via ACP

Hipótese: o coordenador pode aceitar uma intenção e produzir um plano aprovado
pelo operador usando apenas uma sessão ACP para a geração.
Execute `mvn -Dtest=AcpPlanningTest test` com Java 25. O agente de teste
determina a resposta e permite verificar a aprovação obrigatória, a rejeição
de agentes desconhecidos e a rejeição de texto após o objeto JSON.
Para testar um agente real, use o procedimento no [README](../../README.md#planejamento-via-acp).
O teste controlado não mede a qualidade do plano, a frequência de respostas
fora do formato ou a latência de um modelo real. Quando um repositório é
autorizado, um teste adicional verifica que a sessão de planejamento inicia em
um worktree contendo os arquivos desse repositório; execute
`mvn -Dtest=AcpPlanningTest#plannerReceivesSingleRepositoryAsWorktree test`.

## 10 · Handoff Git entre tarefas

Hipótese: uma tarefa dependente pode trabalhar sobre os arquivos reais produzidos no mesmo repositório sem abandonar workspaces isolados. O teste controlado cria um repositório Git local, submete duas tarefas encadeadas e verifica que o commit da primeira vira o SHA de entrada da segunda. Execute `mvn -Dtest=LabTest#gitRepositoriesMaterializeDependencyArtifactsInDependentWorktree test` com Java 25.
O teste usa agentes simulados e repositório local. Conflitos de merge, repositórios remotos autenticados, múltiplos repositórios, artefatos grandes e políticas de limpeza ainda dependem de experimentos adicionais.

## 11 · Observabilidade de sessões ACP

Hipótese: a API pode expor resumos úteis sem reter todo o volume em memória, enquanto o workspace preserva o histórico completo. Os testes verificam eventos estruturados com `type`, `sessionId`, `timestamp` e `details`, além de `<workspace>/.orchestration/events.jsonl` com update ACP completo em JSON Lines. Execute `mvn -Dtest=LabTest#directDelegationProducesFileAndAcpEvidence,LabTest#sessionEventsExposeToolAndUsageDetails test`.
O arquivo fica dentro do sandbox do agente e não é inviolável. Em repositórios Git, `.orchestration/` é excluído do handoff. A retenção em memória permanece limitada a 64 eventos por tarefa; `eventsOmitted` informa os descartes.

## 12 · Gate de verificação com remediação

Hipótese: uma tarefa não deve liberar dependentes apenas porque o agente encerrou o turno; critérios declarativos podem bloquear essa liberação e alimentar uma remediação limitada. Os testes criam repositório local e agente simulado: a primeira implementação falha no comando de aceite, a remediação cria o arquivo exigido e a segunda verificação libera o dependente; sem melhoria do artefato, as tentativas terminam como `INCOMPLETE` e o dependente fica `SKIPPED`. Execute `mvn -Dtest=LabTest#acceptanceFailureTriggersRemediationBeforeReleasingDependency,LabTest#exhaustedAcceptanceMarksIncompleteAndSkipsDependency test` com Java 25.

Os verificadores atuais são genéricos (`command` e `artifact-policy`). Eles não implementam SDD4J nem julgamento semântico; essas políticas precisam ser expostas pelo repositório como comandos ou por um verificador futuro. Tarefas sem `acceptance` continuam compatíveis com o comportamento anterior.
