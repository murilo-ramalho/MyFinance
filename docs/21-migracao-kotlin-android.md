# 21 — Migração para Kotlin e Android nativo

## Objetivo e situação

Migrar o myFinance para **Kotlin e Jetpack Compose**, mantendo o aplicativo Android offline, sem backend, e preservando os registros e as regras financeiras existentes. A migração será desenvolvida inicialmente em uma instalação isolada, com dados fictícios. A substituição do aplicativo atual depende das provas de compatibilidade, restauração e revisão humana descritas neste plano.

O código de referência usa TypeScript, React Native e bibliotecas Expo. A falha observada no emulador envolveu o cliente de desenvolvimento tentando usar descoberta de rede sem a permissão `INTERNET`; ela não demonstra, por si só, que os dados tenham sido enviados. A migração para Kotlin é uma decisão de plataforma para o projeto Android, não uma garantia automática de segurança ou de correção financeira.

## Situação da implementação — 05/12/2026

A instalação Kotlin permanece isolada, com identificador separado e dados somente sintéticos. A etapa 1 avançou com a matriz de dados, fixtures e comparação de 126 casos do domínio; a versão, assinatura e esquema do cofre instalado do usuário continuam desconhecidos e não foram inspecionados.

A prova técnica da etapa 2 foi implementada no código principal: leitura e escrita do envelope v1, validação do livro, abertura exclusiva com SQLCipher, migrations v1–v3 e restauração integral por transação com comparação de revisão. No AVD Android 37, a prova recusou senha incorreta e envelope adulterado, confirmou rollback em falhas de migration e restauração e comparou o conteúdo restaurado. O teste de compatibilidade usa o mesmo codec de produção e passou em 15 casos TypeScript → Kotlin e 2 Kotlin → TypeScript. A prova AVD atual também criou, fechou e reabriu um perfil fictício protegido por senha, confirmou livro inicial vazio e recusou senha incorreta; a tela Compose de desbloqueio abriu com esse perfil. Não houve acesso ao cofre atual nem restauração de arquivo real.

A etapa 3 segue em implementação: `VaultService` protege a chave SQLCipher no envelope v1 de senha, mantém sessão cifrada e recupera a criação inicial interrompida; `BiometricKeyWrapper` vincula um payload do perfil a uma chave AES-GCM do Android Keystore, usada por `BiometricPrompt.CryptoObject`, com senha local preservada como alternativa. O app permite reconfigurar ou remover a opção biométrica e bloqueia sessões concluídas enquanto a Activity está em segundo plano. A prova de biometria autorizada e invalidada em dispositivo ainda não foi executada.

A etapa 4 está parcial. `BookStructureChecks`, compatibilidade do envelope e do livro, migrations v1–v3, restauração transacional e `BookCommandService` estão no código principal. O serviço grava e edita movimentações simples, cria séries mensais inclusivas até 36 meses, cria operações parceladas com pagamento inicial, liquida parcelas, corrige pagamentos com motivo, solicita/recebe/cancela reembolsos, cria contas, registra transferências, atualiza reservas limitadas ao saldo de caixa e cria/encerra projetos. As mutações de projeto verificam nome duplicado, vigência e data de encerramento, com auditoria e idempotência. `BookMovementQueries` deriva um único fluxo de caixa a partir de movimentações, obrigações, liquidações, reembolsos, transferências e negociações; não persiste linhas derivadas. `BookFinancialQueries` calcula resumo histórico, projeções mensais e saldo de contas de caixa usando o domínio Kotlin. `BookProjectQueries` resume entradas e saídas do fluxo derivado por realizado, compromisso e previsão. A lista mensal Compose usa a consulta derivada e não oferece edição simples para eventos derivados. A tela Organizar agora expõe criação de conta, transferência, reserva, criação/encerramento de projeto e o resumo do fluxo ligado a cada projeto; as Visões exibem caixa por conta e projeções; Início apresenta mês atual e próximo. Esses resumos consomem consultas de domínio, sem cálculo financeiro na UI.

A prova sintética no AVD Android 37 confirmou rateio de R$ 100,01 em 3 parcelas (R$ 33,34, R$ 33,34 e R$ 33,33), vencimentos de 31/01, 28/02 e 31/03, pagamento inicial de R$ 40,00, liquidação posterior, correção de R$ 10,00 para R$ 9,00 com before/after e retry sem duplicação. Confirmou também reembolso pendente como previsão, recebimento como caixa realizado na data efetiva, cancelamento somente enquanto pendente, crédito recebido aplicado à projeção do cartão, rejeição de excesso, mês curto `skip`, crédito esgotado, correção sem motivo e troca de vínculo, sem gravar os casos inválidos. A comparação com a referência TypeScript passou para resumo histórico, projeção de outubro a dezembro/2026 e saldo por conta. A transferência entre contas manteve o consolidado e atualizou os dois saldos; reserva dentro do saldo foi salva sem mexer no caixa, retry não duplicou e valor excedente foi recusado. A criação de conta sintética preservou o caixa e a tentativa de reescrever seu tipo foi recusada sem alteração parcial. A expansão da série mensal simples aparece como previsão virtual na lista e na projeção, preservando a data de fato, o deslocamento da data de caixa, exceções e a primeira ocorrência materializada sem duplicar. O bloco Kotlin de projetos foi compilado e incluído na prova do AVD: a fixture Alimentação soma R$ 485,00 realizados e R$ 420,00 previstos; criar projeto não altera caixa, retry não duplica, nome repetido e registro/encerramento fora da vigência falham, a categoria Projeto vincula um lançamento e encerrar mantém seu histórico. A etapa de estoque agora inclui `BookStockQueries` e comandos auditados para item, compra, consumo/perda e custo produtivo. Compra e lote são atômicos e idempotentes; quantidades disponíveis, compradas, consumidas e perdidas são derivadas com inteiros escalados; unidade não pode mudar depois de uma compra; consumo acima do saldo e lote com custo acima da operação são recusados sem gravação parcial. Custo produtivo pode ser vinculado a projeto e venda do mesmo projeto e não cria saída de caixa. No CT-072 do AVD, 2,500000 g comprados, 1,250000 g consumidos e 0,250000 g perdidos deixaram 1,000000 g disponíveis; retry não duplicou registros e o custo de R$ 7,00 não alterou o caixa. O APK é `br.com.myfinance.kotlin.isolated` e usa exclusivamente dados artificiais. Ainda faltam edição de projeto; comandos e visões de investimentos e orçamento; saldo patrimonial e disponível seguro; séries condicionais/por execução e ações de edição/cancelamento em lote; telas e ações avançadas de operações, pagamentos e reembolsos; e o repositório completo de publicação do estado após commit. Pagamentos continuam exigindo revisão humana antes de qualquer uso com dados reais.

A etapa 5 agora inclui perfil/desbloqueio, lista de movimentos simples, derivados e previsões mensais virtuais, formulários de movimentação, conta, projeto, operação parcelada, pagamento, transferência, reserva, item e movimentação de estoque e custo produtivo; seletor de categoria com projetos, seletores nativos de data, repetição mensal, navegação entre Início/Movimentações/Visões/Organizar/Perfil e fluxos de backup via Storage Access Framework. O Início apresenta os dois meses de caixa projetado; Visões exibem saldos por conta; Organizar permite criar contas, projetos, operações e parcelas, registrar pagamentos parciais, transferências, reservas, compras, consumo e perdas de estoque, e consultar quantidade disponível. Custos produtivos podem ser informados por projeto e não criam saída de caixa. `BookOperationQueries` monta a lista de parcelas em aberto com o valor já pago e o restante exato, e `BookStockQueries` deriva posições exatas de estoque, sem SQL nem cálculo financeiro na UI. Projetos mostram vigência, estado e fluxo acumulado separado por natureza, e podem ser encerrados escolhendo uma data. A lista e a projeção expandem séries mensais simples até seu término, mantendo o vínculo da regra e sem gravar previsões virtuais. Saldos iniciais negativos e reservas de valor zero podem ser digitados sem alterar o parser padrão de valores. Eventos de operação, pagamento, reembolso, transferência ou investimento aparecem na lista sem ação de edição como lançamento simples; edição/cancelamento de operação, correção de pagamento e os fluxos próprios de reembolso ainda faltam. A prova debug no AVD cobre valores negativos/zero, consulta de parcela parcialmente quitada, recorrência com datas de fato/caixa diferentes, criação/classificação/encerramento de projeto e CT-072 de estoque/custo produtivo, e apaga o cofre sintético criado durante a execução. Um smoke test via ADB confirmou o seletor nativo, área visível com IME aberto e retorno à tela de perfil vazio. A restauração autentica e valida o arquivo, mostra uma prévia e só cria um perfil novo; recusa substituir perfil existente. A exportação reautentica com a senha local, solicita uma senha de recuperação independente e grava apenas o envelope cifrado. A jornada completa de arquivo pela UI ainda não passou em ponta a ponta. A inspeção do APK release confirmou que ele não declara a permissão `INTERNET`. O aplicativo permanece isolado e não substitui o instalado. Recuperação em telefone físico, prova biométrica em dispositivo, transição completa de arquivo legado e revisão humana de segurança/migrations seguem pendentes antes de qualquer uso com dados pessoais.

## Mapeamento do aplicativo atual

| Área | Referência atual | Responsabilidade no Kotlin |
|---|---|---|
| Entrada e sessão | [AppEntry.tsx](../mobile/AppEntry.tsx) | Perfil local, abertura e bloqueio do cofre, proteção visual e acesso ao backup. |
| Telas e navegação | [App.tsx](../mobile/App.tsx), [FinanceWorkspace.tsx](../mobile/src/ui/FinanceWorkspace.tsx) | Início, Movimentações, Visões, Organizar e Perfil; formulários, filtros e ações. |
| Dinheiro e quantidades | [money.ts](../mobile/src/domain/money.ts), [exact.ts](../mobile/src/domain/exact.ts) | Centavos inteiros, quantidades exatas, limites e rateios determinísticos. |
| Datas e projeções | [dates.ts](../mobile/src/domain/dates.ts), [movements.ts](../mobile/src/domain/movements.ts), [projections.ts](../mobile/src/domain/projections.ts) | Datas civis, saldos, caixa diário, projeções e diferenças entre previsto e realizado. |
| Comandos e regras | [book.ts](../mobile/src/domain/book.ts), [bookCommands.ts](../mobile/src/domain/bookCommands.ts), [bookSelectors.ts](../mobile/src/domain/bookSelectors.ts) | Validação de operações, saldos, parcelas, reembolsos, reservas, estoque, auditoria e idempotência. |
| Séries | [recurrences.ts](../mobile/src/domain/recurrences.ts) | Regras, previsões, ocorrências, exceções e alcance das alterações. |
| Persistência | [financeStore.ts](../mobile/src/application/financeStore.ts), [bookRepository.ts](../mobile/src/persistence/bookRepository.ts) | Publicar o estado somente após commit, manter transações, revisão e integridade. |
| Cofre | [vault.native.ts](../mobile/src/platform/vault.native.ts), [pendingBook.ts](../mobile/src/platform/pendingBook.ts) | Abertura cifrada, desbloqueio, bloqueio, proteção da chave e recuperação da criação inicial interrompida. |
| Backup e intercâmbio | [envelope.ts](../mobile/src/security/envelope.ts), [movementCsv.ts](../mobile/src/application/movementCsv.ts) | Ler backups existentes, validar restauração e preservar o comportamento do CSV. |

### Dados que precisam sobreviver

O livro contém movimentações, contas, categorias, projetos, cartões, operações, parcelas, pagamentos, reembolsos, transferências, reservas, aquisições, orçamentos, estoque, custos de produção, ativos, negociações e ferramentas. Contém também regras de recorrência e exceções, preferências, auditoria e identificadores de requisições.

Não basta comparar o saldo final: a conferência deve preservar **IDs, registros, vínculos, datas, valores, estados, histórico, previsões-base e requisições idempotentes**. Dados semelhantes não são automaticamente duplicados; «LETREIRO» e «ZOKI» no mesmo dia e valor continuam sendo vendas distintas.

### Banco e versões

O repositório atual usa SQLite com SQLCipher. O esquema registra metadados do livro, tabelas com `id` e `payload` JSON, campos gerados para relacionamentos, restrições monetárias, requisições e auditoria. A gravação usa transação e verifica revisão concorrente; as migrations são aplicadas em ordem, com rollback em caso de falha.

O código registra as [migrations 1, 2 e 3](../mobile/src/persistence/migrations/index.ts). Isso não determina qual versão está no aparelho do usuário: a versão instalada e o conteúdo do cofre precisam ser identificados sem expor dados ou chaves. A migration v3 e alterações em segurança, pagamentos e cancelamentos em lote exigem revisão humana conforme [AGENTS.md](../AGENTS.md) e [documento 17](17-ameacas-agentes-e-auditoria.md).

A versão Kotlin deve inicialmente ler o esquema existente. Uma eventual reorganização de tabelas deve ser tratada como outra migração, com justificativa, cópia de segurança, transação e testes próprios. Não executar `cipher_migrate` ou outro comando destrutivo no banco original como tentativa de diagnóstico.

### Proteção da chave e formato do backup

A chave do banco é aleatória e distinta da senha. O app atual armazena material protegido pelo Expo SecureStore; no Android ele usa armazenamento privado e Android Keystore. O acesso por biometria precisa estar ligado ao uso criptográfico da chave, com a senha local como alternativa. Copiar apenas o arquivo do banco não comprova que a nova versão conseguirá recuperar a chave.

O envelope atual é versionado e usa scrypt com perfil `N=131072`, `r=8`, `p=1` e AES-256-GCM. O cabeçalho é autenticado e contém finalidade, versão e parâmetros; a ordem de serialização usada como dados autenticados faz parte da compatibilidade. A implementação Kotlin deve ler e validar o formato existente usando bibliotecas revisadas, com testes de interoperabilidade; não deve criar criptografia própria.

A recuperação por backup usa senha independente do dispositivo. A validação deve confirmar conteúdo, versão, limites, vínculos e integridade **antes de substituir qualquer livro**. Mudanças na biometria podem invalidar o material protegido. A documentação do Expo informa que o SecureStore do Android não é preservado após a desinstalação. Por isso, não desinstalar, limpar dados ou trocar a instalação existente durante as provas. [Expo SecureStore](https://docs.expo.dev/versions/v58.0.0/sdk/securestore/)

## Invariantes para a implementação Kotlin

- Dinheiro permanece em centavos inteiros com moeda explícita; quantidades usam representação decimal exata. Preservar também os limites aceitos pela versão TypeScript, sem depender de `Float` ou `Double` para valores financeiros.
- Data do fato, vencimento, previsão, pagamento efetivo, hora opcional e data de registro permanecem conceitos distintos. Não inventar hora para dados antigos.
- Edição retroativa recalcula os períodos afetados; saldos negativos continuam visíveis. Transferências, reservas e custo de produção não criam receitas ou despesas duplicadas.
- Compra no cartão, obrigação, fatura e pagamento não são a mesma saída. Pagamentos parciais, antecipados ou atrasados preservam os vínculos e as datas reais.
- Reembolsos permanecem vinculados ao original, com limite para parciais; valor a receber não entra no caixa antes do recebimento.
- Recorrência não é parcelamento. As ocorrências futuras são previsões, com identidade estável, exceções e alcance explícito; pagamentos históricos não são apagados. A repetição do formulário admite até 36 meses, incluindo o primeiro, e ajusta dias inexistentes ao último dia do mês.
- A abertura do livro pode mudar após um registro retroativo ou restauração; o mês inicial guardado no perfil não deve ser usado como igualdade obrigatória que bloqueie o cofre.
- Comandos compostos são atômicos e idempotentes. Preservar o conteúdo e a interpretação das requisições históricas; diferenças de serialização entre Kotlin e JavaScript devem ser testadas.

As regras completas continuam em [02 — Regras de negócio](02-regras-de-negocio.md), [13 — Movimentações](13-movimentacoes-e-lista.md), [14 — Estornos e cancelamentos](14-acoes-estornos-cancelamentos.md) e [15 — Recorrências](15-recorrencias-condicionais-series.md).

## Etapas e critérios de avanço

### 1. Congelar a referência

1. Identificar a versão do aplicativo instalado, o certificado de assinatura, o esquema e a versão/configuração efetiva do SQLCipher, sem coletar dados financeiros ou segredos.
2. Registrar o comportamento atual e preparar fixtures sintéticas para os cenários de [08 — Testes e aceite](08-testes-e-aceite.md) e [18 — Cenários de aceite](18-cenarios-de-aceite.json).
3. Inventariar as operações, campos, vínculos, APIs nativas e testes que devem ser preservados, incluindo séries simples, cancelamento e recuperação de criação interrompida.

**Avançar quando:** existir uma matriz de funcionalidades e dados, com resultados esperados e limitações conhecidas. A versão do cofre pessoal permanece desconhecida até ser verificada com segurança.

### 2. Prova Kotlin isolada de backup e SQLCipher

1. Criar uma instalação Kotlin separada, com outro identificador, sem acesso presumido ao cofre atual.
2. Gerar um backup **fictício** com a implementação atual e implementar a leitura e autenticação do envelope no Kotlin.
3. Restaurar em banco SQLCipher de teste e comparar registros, vínculos, saldos, séries, histórico e requisições.
4. Testar senha incorreta, conteúdo adulterado, versão desconhecida, truncamento e interrupção antes do commit.

**Avançar quando:** a restauração fictícia reproduzir os dados e resultados esperados, os casos inválidos forem recusados sem escrita parcial e a ausência de SQLCipher fizer a aplicação falhar fechada.

### 3. Escolher e provar a transição do cofre

Avaliar dois caminhos, mantendo a instalação antiga e seu cofre intactos durante a prova:

- **Backup e restauração:** o app antigo exporta um backup autenticado; o Kotlin valida e restaura em instalação separada. Testar em outro dispositivo ou emulador, usando somente a senha de recuperação.
- **Atualização sobre a instalação existente:** manter identificador e assinatura compatíveis e provar, em instalação sintética, o acesso ao material existente do SecureStore/Keystore e ao banco SQLCipher. A compatibilidade das chaves, arquivos, versões de biblioteca e opções de abertura não é presumida.

O Android exige identificador e certificado compatíveis, entre outras condições, para aceitar uma atualização sobre o aplicativo instalado. [Android: atualizações de aplicativos](https://developer.android.com/google/play/app-updates)

**Avançar quando:** um caminho estiver comprovado de ponta a ponta, houver recuperação independente testada e a revisão humana tiver aprovado segurança e migrações. Se o app antigo não abrir, se não houver backup validado ou se a chave não puder ser recuperada, interromper a transição dos dados reais e resolver o acesso primeiro.

### 4. Portar o domínio e a persistência

1. Portar primeiro dinheiro, quantidades, datas, saldos e projeções; comparar os resultados Kotlin com os resultados TypeScript para os mesmos dados sintéticos.
2. Portar comandos de movimentação, contas, pagamentos, parcelas, reembolsos, séries, estoque, reservas e demais módulos sem alterar suas regras incidentalmente.
3. Reproduzir transações, validação, FKs, revisão, auditoria e idempotência no repositório Kotlin.
4. Exercitar compatibilidade e rollback com bancos sintéticos nas versões 1, 2 e 3; recusar versão mais recente desconhecida sem modificá-la.

**Avançar quando:** os cenários positivos, negativos e de borda produzirem resultados equivalentes; uma falha intermediária não publicar estado nem deixar gravação parcial.

### 5. Construir a interface Android

Implementar em Compose os fluxos de perfil e desbloqueio, Início, Movimentações, criação e edição, calendário, repetição mensal, Organizar, Visões e backup. A interface deve chamar o domínio; não calcula saldos nem acessa SQL diretamente.

Testar teclado, áreas seguras, calendário, navegação e acessibilidade em tamanhos de tela diferentes. O suporte Android à biometria permite vincular o diálogo a operações criptográficas com `CryptoObject`; a prova deve demonstrar que a chave protegida não é liberada sem a autenticação exigida. [Android: autenticação biométrica](https://developer.android.com/identity/sign-in/biometric-auth)

**Avançar quando:** as jornadas críticas funcionarem com dados fictícios no emulador, incluindo fechamento e reabertura do aplicativo.

### 6. Validar atualização e recuperação

Executar a comparação entre TypeScript e Kotlin, persistência cifrada, senha correta e incorreta, biometria cancelada ou alterada, bloqueio em segundo plano, falha de escrita, backup adulterado e recuperação em outro aparelho. Validar migração e atualização primeiro em instalação fictícia com a mesma combinação de identificador e assinatura planejada para a entrega.

O fluxo Maestro existente contém limpeza de estado. Executá-lo somente em uma instalação de teste isolada; não apontá-lo para o cofre pessoal. Testes de Node com SQLite sintético e mocks não substituem SQLCipher, Keystore e biometria no build Android.

**Avançar quando:** os testes e a revisão humana estiverem concluídos, com evidências em emulador e telefone físico, e a recuperação do backup em outro dispositivo tiver sido confirmada.

### 7. Transição dos dados pessoais

1. No aplicativo atual, produzir um backup cifrado com senha de recuperação independente.
2. Confirmar a restauração desse backup no Kotlin em instalação separada e conferir saldos, histórico, vínculos e séries.
3. Verificar que o pacote, a assinatura e o caminho de atualização escolhidos correspondem à prova realizada.
4. Somente após revisão humana e autorização para a atualização, aplicar o procedimento validado. Não desinstalar ou limpar o app antigo como solução de instalação.
5. Preservar o aplicativo antigo e o backup até a conferência final e manter um caminho de recuperação testado.

Nenhuma dessas etapas exige enviar registros, chaves ou senhas a um servidor ou a ferramentas de teste. Os testes automatizados e evidências devem usar dados fictícios.

## Critérios de aceite da migração

- Backup antigo é validado e restaurado no Kotlin, com registros, valores, datas, IDs, vínculos, auditoria e requisições preservados.
- Saldos diários e mensais, incluindo negativos e alterações retroativas, correspondem aos da versão de referência.
- Pagamentos antecipados ou atrasados, reembolso parcial e pendente, cartão, estoque, previsão versus realizado e série com exceção não criam duplicidades.
- Uma série até a data escolhida respeita meses curtos; um financiamento com quatro parcelas pagas e oito canceladas preserva os quatro pagamentos.
- Senha e biometria passam nos testes positivos e negativos; chave incorreta, SQLCipher ausente e backup adulterado não abrem nem modificam o cofre.
- Falhas durante commit, migration ou restauração deixam o estado anterior íntegro. A recuperação é confirmada em outro dispositivo.
- Nenhuma versão é instalada sobre o cofre pessoal antes da revisão humana exigida e da confirmação do caminho de recuperação.

## Referências

- [06 — Segurança](06-seguranca.md), [07 — Backup e intercâmbio](07-backup-e-intercambio.md) e [20 — Implementação dos registros locais](20-implementacao-registros-locais.md).
- [SQLCipher para Android](https://www.zetetic.net/sqlcipher/sqlcipher-for-android-community/) e [API e compatibilidade SQLCipher](https://www.zetetic.net/sqlcipher/sqlcipher-api/).
- [Expo SecureStore](https://docs.expo.dev/versions/v58.0.0/sdk/securestore/) e [Android: atualizações de aplicativos](https://developer.android.com/google/play/app-updates).
