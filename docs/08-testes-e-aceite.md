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
| CT-071 | Criar, editar e encerrar projetos com registros vinculados | Projeto é auditado e idempotente, não altera caixa; seletor usa a categoria Projeto; edição de nome/descrição preserva vigência, encerramento e vínculos históricos; nome repetido e registro/encerramento fora da vigência falham; fluxo permanece separado por natureza |
| CT-072 | Registrar itens, compra, consumo, perda e custo produtivo de estoque | Compra e lote são atômicos e idempotentes; saldo exato separa comprado, consumido e perdido; excesso de consumo, troca de unidade com compras e lote acima do valor da operação falham sem gravação parcial; custo produtivo não altera caixa |
| CT-073 | Criar e revisar orçamento mensal por categoria | Gasto deriva de movimentos efetivos e operações na data do fato; revisão preserva a base inicial; orçamento não altera caixa; zero é aceito sem percentual; retry é idempotente; mês/categoria duplicados, mês inválido, categoria inexistente, valor negativo ou acima da precisão segura falham sem gravação parcial |
| CT-074 | Registrar ativo, aporte e resgate parcial de investimento | Avaliação manual separa valor de mercado, custo e ganhos realizados/não realizados; patrimônio inclui saldo da conta de investimento e posição marcada; caixa não muda para operação em conta de investimento; retry não duplica; excesso de unidades ou baixa de custo inconsistente é recusado |
| CT-075 | Calcular disponível seguro com contas elegíveis e horizonte configurado | Usa próxima entrada prevista ou horizonte de 30/90 dias, reservas elegíveis e margem; cenário conservador exclui entradas previstas, esperado as inclui; saldo mínimo, data de insuficiência e resultado negativo permanecem distintos |
| CT-076 | Revisar operação parcelada, corrigir pagamento, pedir/cancelar reembolso, reagendar e dispensar obrigação | Rateio mantém IDs, vencimentos e histórico; total abaixo do já pago falha; correção exige motivo; reagendamento preserva vencimento; dispensa de compromisso exige confirmação explícita; pagamentos não são apagados |
| CT-077 | Editar exceção e encerrar série mensal simples | Pular uma ocorrência mantém os demais meses; editar uma ocorrência altera somente descrição, valor e data do fato dela, preservando a data de caixa e as demais; retry não duplica; encerrar esta e próximas mantém fatos já realizados e meses anteriores |
| CT-078 | Importar e exportar backup sintético pela interface Android | Selecionar backup TypeScript pelo SAF, validar a prévia e restaurar; exportar em arquivo cifrado pelo SAF; descriptografar no TypeScript e comparar o livro inteiro; restaurar novamente pela UI após limpar somente o AVD descartável |
| CT-079 | Keystore indisponível durante ativação biométrica offline | Ativação falha fechada; não aparece desbloqueio biométrico sem envelope salvo; senha local continua disponível; app não declara `INTERNET` |
| CT-080 | Projetar, concluir e materializar recorrências gerais | Mensal respeita exceções e data final; intervalo de 15 dias gera 05/12, 20/12 e 04/01 e busca a ocorrência de 20/12 para 18/12; após execução reancora a previsão; a data da próxima entrada usa a execução real; materialização cria operação e obrigação ligadas atomicamente e é idempotente; condição note-only não cria fluxo e exige descrição |
| CT-081 | Cancelar uma operação de 12 parcelas com quatro pagamentos efetivados | Sem confirmação de dispensa, recusa sem commit; após confirmação, cancela as oito parcelas em aberto, preserva os quatro pagamentos e a auditoria; retry não duplica; segunda tentativa sem pendências é recusada |
| CT-082 | Aplicar os quatro alcances de cancelamento em recorrências | Cancelar pendências materializadas ou previsões mensais virtuais preserva pagamentos integrais/parciais e mantém a regra ativa; cancelar esta ocorrência cria exceção e cancelar esta/próximas encerra a partir da âncora; cancelar regra contratual exige confirmação e preserva liquidações |
| CT-083 | Jornada UI de perfil, datas e repetição mensal no Android isolado | Criar perfil sintético, mudar a data do fato pelo seletor nativo e confirmar que a data de pagamento acompanha; definir pagamento diferente manualmente; salvar repetição mensal até o próximo mês; forçar encerramento, desbloquear e confirmar datas distintas e previsão após reabertura; não ocorre crash e a limpeza atinge somente o pacote isolado |
| CT-084 | Validar cadastros auxiliares, conversão de aquisição e intercâmbio CSV Kotlin | Categoria/cartão e aquisição são auditados; planejar não muda caixa; converter a aquisição cria operação/parcelas vinculadas atomicamente e é idempotente; custo por uso usa arredondamento exato; CSV citado/formulado passa por prévia, sinaliza IDs existentes sem sobrescrever, rejeita referências/datas/cabeçalho/IDs inválidos e aplica limites de arquivo/linha/campo |
| CT-085 | Jornada UI de conta, transferência, parcela, pagamento e reembolso | Criar perfil e contas digital/física; registrar transferência de R$ 1,00; criar operação de R$ 12,34 em duas parcelas; pagar R$ 6,17 e solicitar/receber reembolso parcial de R$ 2,00; forçar encerramento e desbloquear; confirmar contas, operação, pagamento e reembolso recebido na UI; limpeza restrita ao pacote Kotlin isolado |
| CT-086 | Jornada UI de ativo de investimento e negociação parcial | Criar conta com R$ 1.000,00 e ativo avaliado em R$ 60,00/unidade; comprar 2 unidades por R$ 100,00; vender 0,5 unidade por R$ 35,00 com custo baixado de R$ 25,00; após reabertura, confirmar caixa de R$ 935,00, posição de 1,5 unidade/custo de R$ 75,00, mercado de R$ 90,00 e ganhos realizado/não realizado de R$ 10,00/R$ 15,00 |
| CT-087 | Jornada UI de projeto, estoque e custo produtivo | Criar conta com caixa zero, projeto e item; comprar 2,5 unidades por R$ 15,00, consumir 1,25 e registrar perda de 0,25; salvar custo produtivo de R$ 7,00; após reabertura, confirmar 1 unidade disponível e caixa de R$ 0,00 |
| CT-088 | Jornada UI de revisão de operação, correção de pagamento e cancelamento | Criar operação de R$ 12,00 em duas parcelas, pagar R$ 3,00 parcialmente, revisar para R$ 14,00, corrigir o pagamento para R$ 2,00 com motivo, confirmar dispensa das parcelas restantes; após reabertura, confirmar operação de R$ 14,00, pagamento preservado de R$ 2,00 e nenhuma parcela em aberto |

CT-081 passou na prova SQLCipher em AVD Android 37 temporário. Uma operação sintética de 12 parcelas tinha quatro pagamentos; o cancelamento sem confirmação foi recusado sem alterar auditoria; após confirmação, as oito parcelas abertas foram dispensadas e os quatro pagamentos permaneceram idênticos. Retry não duplicou auditoria e uma nova solicitação sem pendências foi recusada. O AVD terminou sem perfil nem cofre sintético.

CT-082 passou na prova SQLCipher do AVD Android 37 temporário. O alcance “pendentes” cancelou duas obrigações materializadas, preservou uma parcela integralmente paga e outra parcialmente paga, manteve a regra ativa e projetou a próxima ocorrência. Numa série mensal simples, cancelou as previsões virtuais dos meses restantes por exceções, preservou o registro original e manteve a regra ativa; retry não duplicou auditoria. Em outra regra, pular somente novembro preservou outubro e dezembro; encerrar a partir de dezembro deixou apenas outubro. A regra contratual recusou cancelamento sem confirmação; após a confirmação, dispensou as parcelas abertas e preservou o pagamento parcial.

As regressões atuais cobrem CT-051 a CT-088 com fixtures exclusivamente fictícias: tipos de dinheiro, Pix/transferência, migrations v2/v3 com rollback e preservação de vínculos/histórico, importação CSV anterior, navegação pelas visões, datas distintas da compra prevista em cartão, projetos por vigência, estoque e orçamento, investimentos, disponível seguro, perfil local, operação parcelada, pagamentos, reembolsos, fluxos derivados e backup cifrado via SAF e contingência biométrica offline. CT-060–CT-067, CT-069–CT-077, CT-080–CT-082 e CT-084 passaram na prova automatizada SQLCipher do AVD Android 37 por `SQLCIPHER_PROOF_PASSED`, no APK isolado `br.com.myfinance.kotlin.isolated`. CT-078 e CT-079 foram smoke tests manuais por ADB em AVDs descartáveis; CT-083 e CT-085–CT-088 foram jornadas UI automatizadas via ADB. CT-063 verificou pagamento, reembolso pendente/recebido, crédito do cartão e bloqueio de edição simples para registros derivados. CT-064 conferiu os valores da referência TypeScript: resumo histórico de outubro abre em R$ 3.500,00, tem entradas de R$ 4.220,00, saídas de R$ 2.351,50 e fecha em R$ 5.368,50; projeções de outubro a dezembro fecham em R$ 4.663,50, R$ 6.292,00 e R$ 6.292,00, com menores saldos diários de R$ 3.500,00, R$ 4.638,50 e R$ 6.292,00; a saída recorrente prevista em 02/11/2026 determina o menor saldo de novembro. O saldo sintético de dezembro por conta foi R$ 5.276,00 digital, R$ 92,50 físico e R$ 5.368,50 consolidado. O resumo de setembro é indisponível porque precede a abertura do livro sintético. CT-065 verificou transferência digital→físico, retry, reserva por conta e rejeições sem alteração parcial. CT-066 verificou criação de conta sem impacto no saldo e bloqueio da troca do tipo. CT-067 protege o uso opcional de valores negativos/zero sem mudar o parser financeiro padrão. CT-068 foi conferido como smoke test manual via ADB: o calendário abriu, o campo de nome e o de senha ficaram visíveis com o teclado aberto, e o app voltou à tela de perfil vazio sem persistir dados. CT-069 confere a consulta da operação de R$ 100,01 com R$ 40,00 pagos inicialmente: a primeira parcela quitada sai das abertas e as seguintes mostram R$ 26,68 e R$ 33,33 restantes. CT-070 verifica previsões de fevereiro e março para uma série iniciada em 31/01 com data de caixa deslocada para o dia 2, sem duplicar a primeira ocorrência. CT-071 verifica o fluxo do projeto Alimentação da fixture (R$ 485,00 realizados e R$ 420,00 previstos), auditoria, retry, categoria Projeto, edição de nome/descrição sem alterar vigência/encerramento/vínculos/caixa e rejeição de nome duplicado; as verificações de vigência e histórico continuam passando. CT-072 verificou cadastro idempotente de item e compra/lote atômicos; a posição de 2,500000 g, custo atribuído de R$ 15,00, consumo de 1,250000 g e perda de 0,250000 g resultou em 1,000000 g disponível. O retry não duplicou lote nem auditoria; consumo acima do saldo, mudança de unidade após compra e custo do lote acima do valor da operação foram recusados sem estado parcial. O custo produtivo de R$ 7,00 vinculado à venda do mesmo projeto foi salvo sem alterar o caixa; seu retry também não duplicou auditoria. CT-073 provou orçamento de R$ 50,00 com R$ 55,00 de despesas classificadas, desvio de R$ 5,00 (1.000 pontos-base) e caixa inalterado ao criar o plano. A revisão para R$ 60,00 preservou a base inicial de R$ 50,00 e calculou desvio de −R$ 5,00 (−833 pontos-base); valor zero não gerou percentual. Retry não duplicou auditoria, e categoria/mês duplicados, valor negativo, mês inválido, categoria inexistente e valor acima da precisão segura falharam sem gravação parcial. CT-074 passou no AVD: conta de investimento com R$ 200,00 de abertura, compra de 2 unidades por R$ 100,00, posição marcada a R$ 120,00 por unidade, venda parcial de 0,5 unidade, ganho realizado e não realizado calculados separadamente, caixa de pagamentos inalterado, retry sem duplicação e venda excessiva/custo incompatível recusados sem alteração. CT-075 conferiu a fixture com entrada de 27/10, elegibilidade das contas, margem protegida e cenários conservador/esperado; a data do horizonte e o resultado monotônico entre cenários foram confirmados. O app foi então aberto na tela de criação de perfil vazio, confirmando a remoção do cofre de teste.

CT-076 passou na prova SQLCipher do AVD descartável com o APK isolado. A revisão de R$ 100,01 para R$ 100,02 rateou novamente as três parcelas, manteve IDs, vencimentos e o baseline, e recusou total abaixo dos pagamentos existentes sem alteração parcial. Reagendar a terceira parcela mudou somente `plannedOn` e preservou `dueOn`; dispensar duas parcelas de compromisso sem confirmação foi recusado; após confirmação sintética em uma mutação atômica, ambas receberam estado `waived` e o pagamento parcial da segunda permaneceu. O mesmo AVD confirmou correção auditada de pagamento, solicitação/recebimento/cancelamento de reembolso e idempotência. Após a prova, a aplicação abriu sem perfil nem banco sintético. A compilação valida as telas Compose de revisão, correção, reembolso e ações de obrigação; CT-085 cobre a jornada básica de conta, transferência, operação parcelada, pagamento parcial e reembolso. CT-086 cobre a UI de investimentos; os demais fluxos compostos ainda precisam de jornada UI automatizada.
CT-077 passou na prova SQLCipher do AVD descartável. A série sintética de janeiro a março pulou fevereiro sem afetar janeiro/março; a exceção de março alterou título, valor e data do fato para 29/03, mantendo a data de caixa em 02/04 e sem alterar os outros meses. O retry não duplicou auditoria. Encerrar a série a partir de março removeu a projeção futura e preservou o fato já realizado em janeiro; uma posição inválida foi recusada. O perfil sintético foi removido e o app voltou à tela de criação de perfil vazio.
CT-078 passou em um AVD descartável com rede desativada: o seletor SAF abriu um backup criado pela implementação TypeScript `encryptBook`; a prévia mostrou 12 movimentações e 3 contas, e o perfil foi restaurado. Pela UI, a exportação gerou um arquivo cifrado no Downloads; o TypeScript autenticou o envelope e comparou o livro inteiro, sem diferenças. Após limpar somente os dados do app no AVD, a UI selecionou o arquivo exportado e o restaurou em um novo perfil. Senhas aleatórias ficaram somente na memória do processo; perfis, arquivos sintéticos e AVD foram removidos ao final.
CT-079 foi um smoke test manual por ADB num AVD Android 37 com rede desativada e fingerprint virtual cadastrado. A ativação biométrica falhou fechada: o Keystore registrou `ERROR_PENDING_INTERNET_CONNECTIVITY` no Remote Key Provisioning; após trancar, a interface ofereceu somente a senha local, sem ação biométrica. O APK debug não declara `INTERNET`. Isso não prova sucesso biométrico nem invalidação em aparelho físico.

CT-080 passou na prova automatizada SQLCipher em AVD Android 37 temporário, com a instalação Kotlin isolada e dados sintéticos. A regra mensal de novembro/2026 a janeiro/2027 projetou 02/11 e 02/01 e respeitou o pulo de dezembro; a projeção de caixa incluiu a saída de R$ 25,00 em 02/11 e reduziu o menor saldo daquele mês na data correta. A regra após execução reancorou seis meses a partir da execução real de 05/12/2026, informou 05/06/2027 como próxima entrada e materializou uma previsão ligada a operação e obrigação em uma única gravação idempotente. A regra por condição permaneceu note-only, não gerou fluxo e foi rejeitada sem auditoria quando faltou a descrição da condição. A atividade terminou em SQLCIPHER_PROOF_PASSED.

CT-083 passou no AVD Android 37 descartável com o APK `br.com.myfinance.kotlin.isolated`. A jornada automatizada criou perfil com senha aleatória em memória, abriu o formulário Compose, selecionou pelo calendário nativo uma data de fato anterior e confirmou que o pagamento acompanhou a mudança; depois definiu outra data de pagamento, ativou repetição mensal até o mês seguinte e salvou. Após `force-stop`, desbloqueou o perfil e confirmou que o fato, a data de caixa diferente e a previsão do mês seguinte continuaram presentes. O script limpa apenas o pacote isolado no `finally`; não toca no pacote Expo. A primeira execução revelou um crash ao projetar caixa: a tela passava `AAAA-MM-DD` para uma consulta que espera `AAAA-MM`. `MainActivity.publishBookSnapshot` agora passa o mês e a consulta valida esse formato; a jornada completa passou após a correção.

CT-084 passou na prova `SQLCIPHER_PROOF_PASSED` do AVD Android 37 temporário. A prova salvou categoria e cartão; confirmou que aquisição planejada não altera caixa; converteu-a em operação parcelada com vínculo nos dois sentidos, retry sem duplicação e recusa de uma segunda conversão; e verificou custo por uso indefinido com zero usos e de R$ 22,00 após dois usos. O CSV de teste preservou aspas, quebras de linha e separadores, neutralizou uma fórmula na exportação e reverteu o escape na prévia; importou o registro, sinalizou o ID já existente, recusou uma tentativa de sobrescrita sem alterar o livro, manteve retry idempotente e rejeitou cabeçalho incompatível, ID repetido no arquivo, conta inexistente e data futura. Também recusou arquivo acima de 2 MiB, campo acima de 4.000 caracteres e mais de 10.000 registros. Perfis e arquivos da prova eram sintéticos. `:app:assembleDebug`, `:app:lintDebug` e `:app:assembleRelease` passaram; lint registrou 26 avisos e 2 sugestões. Os APKs debug e release não declaram `INTERNET`.

CT-085 passou em jornada automatizada de UI/ADB no AVD Android 37 usando somente `br.com.myfinance.kotlin.isolated`. Criou um perfil sintético com senha aleatória em memória, contas digital e física, transferência de R$ 1,00, operação de R$ 12,34 em duas parcelas, pagamento de R$ 6,17 e reembolso parcial de R$ 2,00 com recebimento confirmado. Após `force-stop` e desbloqueio local, a UI mostrou as duas contas, operação, pagamento e reembolso recebido. O script `android-kotlin/scripts/avd_ui_financial_smoke.py` limpa somente o pacote isolado no `finally`; não leu nem limpou o pacote Expo. A automação oculta o teclado entre campos e normaliza espaços Unicode na leitura de valores formatados.

CT-086 passou em jornada automatizada de UI/ADB no mesmo AVD isolado. Criou conta com R$ 1.000,00, ativo avaliado em R$ 60,00 por unidade, aporte de 2 unidades por R$ 100,00 e resgate de 0,5 unidade por R$ 35,00 com baixa de custo de R$ 25,00. Após `force-stop` e desbloqueio, a UI confirmou caixa de R$ 935,00, 1,5 unidades com custo de R$ 75,00, valor de mercado de R$ 90,00, ganho realizado de R$ 10,00 e não realizado de R$ 15,00. `android-kotlin/scripts/avd_ui_investment_smoke.py` limpa somente o pacote isolado; todos os dados eram sintéticos.

CT-087 passou em jornada automatizada de UI/ADB no AVD Android 37. Criou perfil sintético, conta com caixa zero, projeto e item de estoque; comprou 2,5 unidades por R$ 15,00, consumiu 1,25 e registrou perda de 0,25; salvou custo produtivo de R$ 7,00 sem gerar saída de caixa. Após `force-stop` e desbloqueio, a UI confirmou 1 unidade disponível e caixa de R$ 0,00. `android-kotlin/scripts/avd_ui_stock_smoke.py` limpa somente o pacote Kotlin isolado.

CT-088 passou em jornada automatizada de UI/ADB no AVD Android 37. Criou uma conta sintética de R$ 50,00, operação de R$ 12,00 em duas parcelas e pagamento parcial de R$ 3,00; revisou o total para R$ 14,00, corrigiu o pagamento para R$ 2,00 com motivo e confirmou a dispensa das parcelas restantes. Após `force-stop` e desbloqueio, a UI confirmou a operação revisada, o pagamento de R$ 2,00 e nenhuma parcela aberta. `android-kotlin/scripts/avd_ui_review_smoke.py` limpa somente o pacote Kotlin isolado.

Reexecução em 06/12/2026: CT-083 passou em 1080×2400 e em 720×1600. Na largura menor, o DatePicker nativo expôs o dia em modo spinner com dois dígitos; a automação reconhece esse formato e completou a persistência após reabertura. CT-085, CT-086, CT-087 e CT-088 também passaram em 1080×2400; CT-088 exercitou revisão, correção auditada, dispensa confirmada e persistência após reabertura.
