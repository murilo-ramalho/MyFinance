# 08 — Estratégia de testes e aceite

## Pirâmide pragmática

- **Domínio unitário (maioria):** funções puras de dinheiro, data, saldo, parcelas, envelopes, orçamentos, recorrências e projeção; fixtures sintéticas.
- **Integração SQLite:** constraints, migrations, transações compostas, performance e queries parametrizadas; SQLCipher em build nativo de teste.
- **Fluxos ponta a ponta (poucos e críticos):** desbloqueio, registrar/editar, visualizar projeções, backup, restaurar, autenticação após background.
- **Fuzz/property-based (foco):** entradas CSV, combinações de períodos, valores monetários, sequências de operações e alterações retroativas.
- **Revisão humana e segurança:** ameaça mapeada, dependências, chaves, permissões e fluxo de recuperação.

## Cenários de aceite de negócio (Given/When/Then)

| ID | Dado / quando | Então |
|---|---|---|
| CT-001 | Banco R$ 1.000; transferência R$ 300 para carteira | Banco 700, carteira +300, consolidado não muda |
| CT-002 | Banco R$ 1.000; alocar R$ 300 em emergência | Banco permanece 1.000; livre cai 300 |
| CT-003 | Compra à vista R$ 105 de 3 kg | Caixa −105, estoque +3 kg, métrica R$ 35/kg |
| CT-004 | Consumir 200 g comprados acima | Estoque −200g, custo atribuído R$ 7, sem nova saída de caixa |
| CT-005 | Plano alimentação 600; realizado 636 | Desvio +36 ou +6%; impacto futuro correto |
| CT-006 | Setembro fecha 1.500; lançar hoje despesa paga R$ 250 em setembro | Setembro 1.250; meses seguintes −250, sem alterar agosto |
| CT-007 | Editar despesa histórica 100→130 | Todos períodos afetados −30, auditoria aponta antes/depois |
| CT-008 | Mudar apenas categoria de gasto | Saldo igual; orçamento/relatórios alterados |
| CT-009 | Saldo inicial 1.000; mês resultado −1.300 | Fechamento −300 e próxima abertura −300 |
| CT-010 | Mês termina +500 mas dia 12 saldo −300 | Mostrar menor saldo −300, dia e alerta |
| CT-011 | Compra cartão 1.200/12; depois pagar fatura 100 | Compra 1.200 no consumo; caixa sai 100 só no pagamento; não 1.300 |
| CT-012 | Compra 100/3 | Parcelas rateadas somam exatos 10000 centavos |
| CT-013 | Recorrência semestral prevista 15/07 executada 02/08 | Próxima execução prevista 02/02 seguinte |
| CT-014 | Ocorrência planejada atrasada sem execução | Continua pendente, não cria próxima execução fictícia |
| CT-015 | Previsão R$ 600 reconciliada com despesa R$ 636 | Não conta R$ 1.236; mantém desvio R$ 36 |
| CT-016 | Receber salário previsto | Confirma caixa uma vez; previsões futuras atualizadas |
| CT-017 | Excluir/estornar pagamento parcialmente quitado | Obrigações e saldos coerentes, preservando histórico |
| CT-018 | Saldo em fundo ilíquido R$ 10.000 | “Disponível seguro” não soma automaticamente 10.000 |
| CT-019 | Aplicar cenário conservador sem receita incerta | Disponibilidade diminui ou permanece, sem falsa certeza |
| CT-020 | Abrir mesmo registro para edição | Campos persistidos aparecem, não sobrescritos por defaults “hoje” |
| CT-021 | Alterar data da compra após editar manualmente pagamento | Data de pagamento editada permanece |
| CT-022 | Senha errada ou biometria cancelada | Banco permanece inacessível |
| CT-023 | Build sem SQLCipher | Bloqueia uso de DB, não cria plaintext silencioso |
| CT-024 | Exportar, reinstalar em outro dispositivo, importar | Dados e saldos reconstituídos após senha backup |
| CT-025 | Backup truncado ou senha de backup errada | Banco atual intacto |
| CT-026 | Import CSV malicioso/repetido | Prévia e validação; não executa código nem duplica silenciosamente |
| CT-027 | Edição composta falha na metade | Transação rollback, estado anterior íntegro |
| CT-028 | Alterar regra de recorrência futura | Histórico original permanece, futuro regenerado por regra nova |
| CT-029 | Investimento c/ dividendos previstos | Não registra como recebido antes do evento confirmado |
| CT-030 | Medidas inválidas, quantidade zero em custo por uso | Erro validado, não NaN, divisão por zero ou valores falsos |

## Testes de propriedades importantes

- Para qualquer sequência de transferências internas, soma dos saldos consolidados não se altera (ignorando taxas).
- Para qualquer mês, abertura do mês seguinte = fechamento do anterior.
- Para qualquer alteração retroativa de valor, delta nos dias posteriores é consistente até ocorrência compensatória.
- Para qualquer parcelamento de valor positivo, soma das parcelas em centavos é igual ao valor total.
- Para qualquer reconciliação previsão→realizado, projeção resultante não soma previsto e realizado da mesma obrigação.
- Para qualquer arquivo de backup com tag adulterada, importação rejeita antes de mutar dados.
- Para qualquer lançamento válido, criar e depois estornar restabelece efeitos líquidos conforme os movimentos definidos.

## Gates de release

- Typecheck, lint, testes unitários, testes de integração, testes de migrations e backup restore passam.
- Testes nativos Android para SQLCipher, biometria, troca de credenciais, reinicialização, background e proteção visual passam.
- Testes iOS também antes de anunciar suporte à plataforma.
- Vulnerabilidades de dependências analisadas; scripts/permissions revisados; não existe envio remoto involuntário.
- Critérios de aceite e ameaça mapeada revisados pelo desenvolvedor (a IA não aprova a própria segurança).

## Regra de desenvolvimento

Escrever teste de comportamento antes ou junto da regra crítica; evitar mocks que só testam o próprio mock. Não adicionar proteções especulativas por “talvez”; reproduzir e testar cenários plausíveis, corrigindo o defeito comprovado. Não reduzir testes para facilitar geração de código por agente.


## Cenários adicionais obrigatórios da versão 2

| ID | Cenário | Resultado exigido |
|---|---|---|
| CT-031 | Abrir Início em outubro/2026 | Outubro e novembro aparecem **em sequência** sem troca de filtro |
| CT-032 | Abrir Movimentações em outubro/2026 | Outubro selecionado, todas as situações, horas somente quando disponíveis |
| CT-033 | Importar compra 08/08 sem hora | Exibe apenas a data; não fabrica `00:00` |
| CT-034 | Compra 20/08 de R$169; estorno em 25/08 | −169 no dia 20, +169 no dia 25, saldo líquido 0, ambos auditáveis |
| CT-035 | Compra cancelada com reembolso a receber | Banco não aumenta até confirmação do depósito/crédito |
| CT-036 | Compra R$169; reembolso R$60 + R$109 | total reembolsado 169; terceiro reembolso positivo bloqueado |
| CT-037 | Estorno no cartão, ainda sem crédito bancário | não cria receita bancária |
| CT-038 | Receita venda 120 e outra venda 120 mesmo dia | permanecem distintas, sem fusão automática |
| CT-039 | Série dia 2 entre nov/2026 e jan/2027 | 3 ocorrências, nenhuma em fevereiro |
| CT-040 | Ignorar somente dezembro | novembro/janeiro intactos; dezembro sem saída esperada |
| CT-041 | Financ. 12 parcelas, 4 pagas; cancelar 8 pendentes comprovadamente dispensadas | 4 pagamentos continuam; 8 deixam de ser projetados; sem reembolso inventado |
| CT-042 | Parcela vencida novembro paga outubro | caixa efetivo em outubro, vencimento novembro preservado |
| CT-043 | Parcela novembro paga dezembro | dívida vencida em novembro, caixa efetivo em dezembro |
| CT-044 | Cancelar uma dívida sem comprovada dispensa | não permite «ignorar parcela» como se extinta; oferece reagendar/pagar/registrar dispensa confirmada |
| CT-045 | Mudar valor só da ocorrência de dezembro | série inalterada nos demais meses; exceção persistente após regeneração |
| CT-046 | Aplicação em lote falha na metade | rollback integral de obrigações, eventos e exceções |
| CT-047 | Consumo de filamento antes comprado e custo produtivo informado | estoque reduz; custo informado afeta resultado; banco não sofre segunda saída |
| CT-048 | Saldo outubro 30891 centavos e entradas novembro 241000, saídas 194212 | fechamento novembro = 77679 centavos |
| CT-049 | Planejamento de despesa 600 e confirmação de 636 | desvio +36, caixa contabilizado uma vez |
| CT-050 | Alterar data de pagamento anterior ao vencimento e depois estornar | mês e dia da saída e do crédito corretos; sem remover eventos históricos |

**Fuzzing direcionado:** geração de ações sobre séries, exceções repetidas, estornos parciais, importações com horas ausentes e troca de vencimento/pagamento. Gerador compara saldos recomputados sem cache com os derivados incrementais.

A especificação inclui fixtures sintéticas verificáveis em `docs/18-cenarios-de-aceite.json`.

## Cobertura implementada — 14/11/2026

- **113 testes Node:** dinheiro/datas/projeções, comandos de negócio, armazenamento, SQLite real com dados sintéticos, backup autenticado com provedor Node e CSV. Inclui commit incremental, rollback de falha, recuperação cifrada do livro inicial interrompido, nome de perfil validado/auditado, entradas/saídas sem conta individual, reserva/projeção diária pelo caixa geral, caixa físico separado no subtotal, migrations de categorias e migração do ciclo de projeto com rollback. Executar `npm run test:unit`.
- **50 testes de interface:** navegação, perfil local/edição do nome/atalho de segurança, alternância claro/escuro em perfil, Organizar e formulários, criação/edição, histórico, custos manuais, parcelas/pagamento parcial, reembolso pendente/recebido, transferências, aquisições, recorrências, horários, horizonte, falha de persistência, ciclo de bloqueio, início sem conta/saldo de abertura, fechamento por `×`, filtros de movimentações em janela com rascunho/aplicação/limpeza, projeto como categoria com vigência, encerramento mantendo histórico, Pix/físico e crédito com cadastro do cartão no formulário. Executar `npm run test:ui`.
- **5 fluxos Maestro preparados:** navegação, criação/edição, validação, visões e prova nativa isolada. Maestro não estava instalado e não foi executado; a prova nativa foi aberta manualmente no emulador Android x86_64.

`financeBook.test.ts` cobre parcelas com divisão exata, antecipação/atraso, crédito no cartão versus dinheiro, limites de reembolso, cancelamento 4 pagas/8 dispensadas, reservas por conta e gerais, caixa diário iniciado por saldo sem conta, simulação sem mutação, aquisições, estoque sem novo pagamento, custo produtivo informado, investimentos, ferramentas, orçamentos, recorrências/exceções e saldo de eventos sem conta individual. Horas desconhecidas não criam ordenação intradiária; se todos os pagamentos do dia têm hora observada, o mínimo considera esses horários.

`persistence.test.ts` verifica inicialização/migração inicial idempotente, fechamento/reabertura em arquivo temporário, FKs e centavos inteiros, rollback na substituição e na gravação incremental, conflitos de revisão, estado da aplicação após falha e recuperação de um livro inicial cifrado deixado antes do primeiro commit. O gate recusa o SQLite comum antes de enviar chave ou criar tabelas. SQLite sem cifra é usado **somente no laboratório sintético**, nunca como fallback no app.

`backup.test.ts` verifica recuperação com senha independente, vínculos/histórico, senha errada, adulteração/truncamento, versão/perfil KDF/purpose incompatíveis e validação de schema. O provedor é Node; não comprova o OpenSSL/Keystore no aparelho. `csv.test.ts` cobre fórmulas tratadas como texto, IDs fortes, vendas distintas de mesmo dia/valor, campos citados e recusa de referências inválidas/fluxos compostos.

`movementStore.test.ts` conserva regressões do armazenamento legado em memória. A aplicação atual usa `FinanceStore`, com persistência síncrona transacional antes de publicar o novo estado. Revisões preservam antes/depois, previsão-base e idempotência.

Também executar `npm run typecheck`, `npm run lint` e exportações Metro Android/web. A configuração Android gerada deve conter `expo.sqlite.useSQLCipher=true`; isso não equivale a testar o binário. A prova no emulador passou para SQLCipher, chave, reabertura e backup; biometria cancelada/alterada, interrupção, proteção visual, recuperação após reinstalação e outro aparelho continuam pendentes.

A matriz de entrega, evidências e pendências obrigatórias está em [20 — Implementação dos registros locais](20-implementacao-registros-locais.md). A regra de custo foi ajustada à decisão do usuário: consumo só altera quantidade; custo produtivo é informado diretamente e não causa pagamento.

### Regressões das visões da planilha no shell

| ID | Cenário | Resultado exigido |
|---|---|---|
| CT-051 | Etiquetar um movimento com projeto ou cartão | A etiqueta organiza a visão e não cria um segundo fluxo de caixa |
| CT-052 | Compra de cartão com data de evento diferente da data prevista de caixa | Lista/cartão mostram ambas as datas; resumo de caixa aplica a saída somente na data prevista |
| CT-053 | Saldo com dinheiro digital e físico, mais patrimônio de investimento | Caixa por meio soma ao saldo total; investimento fica fora do caixa e do gasto seguro; reserva não se soma de novo |
| CT-054 | Criar projeto com nome e descrição e classificar entrada e saída nele | Projeto aparece na visão e cada lançamento conserva seu efeito único no caixa |
| CT-055 | Resumir entradas e saídas de um projeto | Líquidos realizado, compromissado, previsto e projetado ficam separados; valor negativo e limite de centavos seguros são preservados |
| CT-056 | Classificar entradas e saídas por débito, Pix, transferência, dinheiro físico ou cartão | Métodos digitais afetam o saldo digital; meio físico altera subtotal físico e saldo consolidado; crédito exige cartão cadastrado e fica como obrigação |
| CT-057 | Atualizar livro com categorias padrão | Projeto, Imprevisto, Lazer (saideira), Recorrente e Extra aparecem; IDs, vínculos, valores e auditoria antigos permanecem |
| CT-058 | Importar CSV do formato anterior sem forma de pagamento | Leitura conserva registros e não inventa se o digital antigo foi Pix ou transferência |
| CT-059 | Abrir e editar o perfil local | Identificador de acesso permanece estável; nome cifrado é validado/auditado; perfil abre segurança/backup e bloqueia a sessão |
| CT-060 | Criar operação de R$ 100,01 em 3 parcelas a partir de 31/01, pagando R$ 40,00 inicialmente | Rateia em R$ 33,34, R$ 33,34 e R$ 33,33; vencimentos seguem 31/01, 28/02 e 31/03; pagamento parcial distribui R$ 33,34 e R$ 6,66; retry não duplica; excesso e política `skip` em mês curto falham sem gravar |
| CT-061 | Parcela de R$ 60,00 com R$ 50,00 pagos; liquidar os R$ 10,00 restantes e repetir a solicitação | Liquidação em dinheiro é registrada uma vez; valor acima do saldo e crédito de cartão esgotado são recusados sem gravar |
| CT-062 | Corrigir pagamento de R$ 10,00 para R$ 9,00 por erro de cadastro | Exige motivo, preserva ID, obrigação e meio de pagamento; auditoria guarda before/after; retry não duplica; excesso, troca de vínculo e ausência de motivo falham sem gravar |
| CT-063 | Consultar compra parcelada com pagamento, reembolso pendente e reembolso recebido | Pagamento entra como caixa na data efetiva; reembolso pendente é só previsão; recebido entra na data recebida; crédito de cartão reduz a obrigação prevista; registros derivados não são editáveis como lançamentos simples |
| CT-064 | Comparar resumo histórico e projeção mensal Kotlin com a fixture TypeScript de outubro a dezembro/2026 | Aberturas, entradas, saídas, fechamentos e menores saldos diários coincidem; mês anterior à abertura retorna indisponível |
| CT-065 | Transferir entre contas e reservar parte do caixa | Transferência mantém o caixa consolidado e muda os saldos das contas; reserva dentro do saldo não muda caixa; retry não duplica; mesma conta e reserva acima do caixa são recusadas |
| CT-066 | Criar conta no livro local e tentar trocar seu tipo | Conta válida é gravada com auditoria sem alterar o caixa; mudança posterior entre conta de caixa e investimento é recusada sem commit parcial |
| CT-067 | Interpretar o saldo inicial de conta em reais | Parser comum continua recusando zero e negativo; modo explícito aceita zero/negativo, respeita centavos e rejeita valor acima do limite seguro |
| CT-068 | Abrir o calendário e focar campos com o teclado aberto no AVD | Seletor nativo abre para o mês inicial; campo focado continua visível com IME; tela respeita a área segura do sistema; abrir e cancelar não cria perfil |
| CT-069 | Consultar obrigações após pagamento inicial parcial de uma operação | Parcela quitada some da lista; parcelas abertas exibem o valor pago e o saldo exato restante em centavos |
| CT-070 | Expandir uma série mensal simples com data de pagamento diferente | A primeira ocorrência permanece única e realizada; as ocorrências seguintes são previsões sem duplicação e mantêm deslocamento mensal independente para o caixa |
| CT-071 | Classificar registros em projetos com vigência e consultar seu fluxo | Projeto é auditado e idempotente, não altera caixa; seletor usa a categoria Projeto; nome repetido e registro/encerramento fora da vigência falham; vínculos históricos e fluxo separado por natureza permanecem |
| CT-072 | Registrar itens, compra, consumo, perda e custo produtivo de estoque | Compra e lote são atômicos e idempotentes; saldo exato separa comprado, consumido e perdido; excesso de consumo, troca de unidade com compras e lote acima do valor da operação falham sem gravação parcial; custo produtivo não altera caixa |

As regressões atuais cobrem CT-051 a CT-072 com fixtures exclusivamente fictícias: tipos de dinheiro, Pix/transferência, migrations v2/v3 com rollback e preservação de vínculos/histórico, importação CSV anterior, navegação pelas visões, datas distintas da compra prevista em cartão, projetos por vigência, estoque, perfil local, operação parcelada, pagamentos, reembolsos e fluxos derivados. CT-060 a CT-067 e CT-069 a CT-072 passaram na prova automatizada do AVD Android 37 por `SQLCIPHER_PROOF_PASSED`, no APK isolado `br.com.myfinance.kotlin.isolated`. CT-063 verificou pagamento, reembolso pendente/recebido, crédito do cartão e bloqueio de edição simples para registros derivados. CT-064 conferiu os valores da referência TypeScript: resumo histórico de outubro abre em R$ 3.500,00, tem entradas de R$ 4.220,00, saídas de R$ 2.351,50 e fecha em R$ 5.368,50; projeções de outubro a dezembro fecham em R$ 4.663,50, R$ 6.317,00 e R$ 6.317,00, com menores saldos diários de R$ 3.500,00, R$ 4.663,50 e R$ 6.317,00. O saldo sintético de dezembro por conta foi R$ 5.276,00 digital, R$ 92,50 físico e R$ 5.368,50 consolidado. O resumo de setembro é indisponível porque precede a abertura do livro sintético. CT-065 verificou transferência digital→físico, retry, reserva por conta e rejeições sem alteração parcial. CT-066 verificou criação de conta sem impacto no saldo e bloqueio da troca do tipo. CT-067 protege o uso opcional de valores negativos/zero sem mudar o parser financeiro padrão. CT-068 foi conferido como smoke test manual via ADB: o calendário abriu, o campo de nome e o de senha ficaram visíveis com o teclado aberto, e o app voltou à tela de perfil vazio sem persistir dados. CT-069 confere a consulta da operação de R$ 100,01 com R$ 40,00 pagos inicialmente: a primeira parcela quitada sai das abertas e as seguintes mostram R$ 26,68 e R$ 33,33 restantes. CT-070 verifica previsões de fevereiro e março para uma série iniciada em 31/01 com data de caixa deslocada para o dia 2, sem duplicar a primeira ocorrência. CT-071 verifica o fluxo do projeto Alimentação da fixture (R$ 485,00 realizados e R$ 420,00 previstos), auditoria, retry, categoria Projeto, rejeições por nome/vigência e preservação do vínculo após encerramento. CT-072 verificou cadastro idempotente de item e compra/lote atômicos; a posição de 2,500000 g, custo atribuído de R$ 15,00, consumo de 1,250000 g e perda de 0,250000 g resultou em 1,000000 g disponível. O retry não duplicou lote nem auditoria; consumo acima do saldo, mudança de unidade após compra e custo do lote acima do valor da operação foram recusados sem estado parcial. O custo produtivo de R$ 7,00 vinculado à venda do mesmo projeto foi salvo sem alterar o caixa; seu retry também não duplicou auditoria.
