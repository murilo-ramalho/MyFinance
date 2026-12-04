# 20 — Implementação dos registros locais — atualização em 14/11/2026

## Atualização da persistência — 14/11/2026

Comandos comuns agora gravam somente registros inseridos, alterados ou removidos, mais a nova revisão de auditoria e a chave de idempotência, dentro de uma única transação. A sessão só publica o novo estado depois do commit. Criação inicial e restauração continuam usando substituição integral atômica do livro.

A inicialização do SQLite aplica migrations numeradas em ordem, cada uma em `BEGIN IMMEDIATE`/`COMMIT`; falha causa rollback da migration em andamento e conserva a última versão completa. Cada versão tem implementação própria em `mobile/src/persistence/migrations/vN.ts`; `index.ts` registra as versões em ordem e não substitui seu conteúdo. A migration v3 acrescenta `effectiveFrom` e `closedOn` aos payloads de projetos antigos como `NULL`, sem adivinhar datas. A v1 cria as tabelas e a v2 insere os tipos padrão de categoria. A v3 atualiza somente payloads de projetos; IDs, vínculos, eventos, dinheiro e auditoria são preservados. Versões desconhecidas continuam sendo recusadas.

A criação do perfil sem conta/saldo de abertura e os lançamentos sem conta individual são mudanças de comportamento sobre os campos persistidos. Reservas gerais omitem `accountId`, cuja coluna gerada aceita `NULL`. O campo JSON `paymentMethod` registra o detalhe novo e permanece opcional para livros/CSV antigos; valores antigos preservam o meio físico/digital/cartão conhecido e não são convertidos em Pix ou transferência. A migration v2 não reescreve movimentos nem liquidações.

Os tipos/categorias iniciais são Projeto, Imprevisto, Lazer (saideira), Recorrente e Extra. Um nome antigo idêntico recebe o tipo correspondente, mantendo seu ID; categorias antigas diferentes permanecem personalizadas e seus movimentos não são reclassificados. Projetos nomeados aparecem no mesmo seletor de categoria com data de início; encerrar grava data auditada e preserva o histórico. A migration v3 conserva início desconhecido para projetos legados.

O nome de exibição do perfil é uma preferência adicional na tabela já existente `preferences`; permanece dentro do livro cifrado e recebe auditoria normal. O identificador usado para desbloquear não pode ser renomeado por essa tela. Isso não exige migration de coluna SQLite.

Verificação em 14/11/2026: 113 testes Node e 50 testes de interface (163 no total), typecheck e lint passaram. O APK release ARM64+x86_64 da versão anterior, incluindo a aba Perfil, compilou, teve assinatura v2 verificada e foi instalado e aberto no AVD após revisão da migration v2; usa certificado debug, não chave pessoal. O manifesto não pede `INTERNET` nem `ACCESS_LOCAL_NETWORK`, mas ainda contém permissões de overlay, captura de tela e mídia/armazenamento legado, que seguem para revisão. A validação nativa já registrada confirmou SQLCipher, recusa sem chave/com chave incorreta, reabertura, restauração para banco com outra chave e rejeição de backup adulterado. A migration v2 foi exercitada em banco sintético, com rollback e preservação de vínculos. A migration v3 também tem cobertura sintética de rollback e preservação do histórico, mas aguarda revisão humana antes de instalar o novo APK ou aplicá-la ao cofre pessoal.

O teste inicial confirmou incompatibilidade entre `react-native-quick-crypto` e Nitro 0.31.10: headers C++ gerados referenciavam `PropNameIDCache`, ausente nessa versão. O pin 0.33.0 resolveu a compilação; revisar as mudanças de dependências nativas antes de uso pessoal. A instalação npm reportou 31 vulnerabilidades baixas/moderadas (1 baixa, 30 moderadas); nenhuma correção automática foi aplicada.

## Estado da entrega

Implementação para revisão e validação com dados fictícios. O app é offline, sem backend, acesso bancário ou execução de pagamentos externos; o release Android também remove a permissão `INTERNET`. A interface de produto abre apenas o perfil local protegido. Um perfil novo não pede conta nem saldo inicial: o livro começa sem movimentos, e os saldos são derivados dos eventos manuais; conta individual é opcional. A criação também pode ativar a biometria Android no SecureStore, mantendo a senha local como alternativa. A entrega não é um APK homologado nem autorização para inserir dados reais.

As três novas documentações foram consideradas junto às regras vigentes; os arquivos originais foram preservados. O [relatório 19](19-revisao-consistencia.md) documenta a primeira etapa e suas pendências históricas. Este documento descreve a implementação posterior.

## Decisões confirmadas pelo usuário

- Pagamentos, faturas, parcelas e reembolsos são **registros manuais**. Registrar cancelamento no app não cancela contrato externo.
- O usuário calcula o **custo tido na produção** e informa diretamente valor, projeto, descrição e data. Vínculo com venda é opcional. Não há média/FIFO nem custo automático a partir do material consumido.
- Dias 29–31 inexistentes usam o **último dia do mês**; os meses seguintes retomam o dia solicitado. Fins de semana/feriados não deslocam registros automaticamente.

## Módulos e comportamento

| Área | Implementação e invariantes |
|---|---|
| Início e lista | Mês atual + próximo; filtro inicial no atual; negativos; retroatividade e transporte de pendências. Histórico com saldo somente desde abertura conhecida. Data do fato, vencimento, previsão e liquidação separados; horas opcionais preservadas. |
| Contas e disponível | Eventos no caixa geral ou em contas digitais/físicas opcionais; transferências internas sem inflar receita/despesa; reservas gerais ou por conta sem dinheiro novo e aviso de insuficiência. Margem, fuso e horizonte até próxima receita ou 30/90 dias configuráveis. |
| Operações e parcelas | Rateio inteiro determinístico; pagamentos parciais/antecipados/atrasados e correção com motivo. Vencimento original preservado; previsão-base não é substituída pelo realizado. |
| Cartão e faturas | Compra gera obrigação, liquidação afeta conta uma vez. Crédito no cartão não é renda bancária e só pode liquidar a partir de seu recebimento. A fatura é agrupada pelo mês do vencimento informado; não há inferência de ciclos bancários/feriados. |
| Reembolso e cancelamento | Crédito vinculado ao original; limites incluem pedidos pendentes ativos. Receber é ação explícita; retirar pedido pendente conserva compra/pagamento. Dispensa exige confirmação; quatro parcelas pagas continuam quando oito são dispensadas. |
| Aquisições | Desejos sem data/preço não entram no caixa. Edição, simulação isolada no mês escolhido e conversão vinculada uma vez em operação. |
| Recorrências | Calendário mensal, intervalo de dias, data final inclusiva, quantidade e indefinido. Exceções individuais, mudança de valor/título a partir de posição e cancelamento com alcance/prévia. Execução efetiva ancora próxima manutenção; condições são anotações acompanhadas manualmente, sem monitoramento automático nem pagamento fictício. |
| Categorias, projetos e orçamento | Tipos padrão Projeto, Imprevisto, Lazer (saideira), Recorrente e Extra; tipos personalizados. Projeto nomeado é uma categoria do tipo Projeto e vínculo para fluxo/custos; início e encerramento limitam classificações novas sem reescrever histórico. Orçamento mensal por categoria mantém base e desvio frente ao fato econômico; etiquetas não duplicam caixa. |
| Estoque e produção | Compras vinculadas, consumo/perda com quantidade exata e validação histórica de disponibilidade. Seis casas decimais na unidade do item; sem conversão automática. Resultado do projeto separa vendas, devoluções efetivas e custos informados. Consumo/custo informado não repetem saída de caixa da compra. |
| Investimentos e ferramentas | Aportes/resgates, quantidades, avaliação e custo baixado informados; valorização não vira recebimento. Custo por uso de ferramenta com residual/despesas atribuídas, indefinido com zero usos. Patrimônio financeiro explicita que não inclui estoque/ferramentas sem avaliação. |
| Histórico | Revisões antes/depois, motivo, instante UTC, requisição idempotente e recusa de reutilização conflitante. Edição de série conserva pagamentos históricos. |
| CSV | Importação com prévia, moeda/referências/datas validadas e IDs fortes; não mescla vendas por data/valor. Fórmulas são texto. Relatório é legível, exige confirmação e não substitui backup. Fluxos compostos exportados não são reimportados como movimentos simples. |

## Persistência e segurança implementadas para validação

`FinanceStore` aplica e valida comandos imutáveis, grava a transação e só então publica o estado. `BookRepository` mantém tabelas locais com payload validado, FKs, constraints monetárias, auditoria/requisições e revisão otimista. Comandos comuns fazem gravação incremental; criação e restauração usam substituição integral transacional. Migrations versionadas v1/v2/v3 são aplicadas uma por vez e atomicamente. Não há migração automática da planilha real ou de outro aplicativo.

O abridor nativo exige `PRAGMA cipher_version` antes de chave, schema e dados; não existe fallback para SQLite comum. Cada sessão abre uma conexão nova. O único valor interpolado no PRAGMA de chave é a representação hexadecimal estritamente validada de 32 bytes aleatórios; valores do usuário usam parâmetros. Erros desse caminho não expõem argumentos SQL.

A chave aleatória do banco é envelopada por senha; a biometria protege material de chave pelo SecureStore com autenticação do SO. Bloquear fecha a conexão e descarta a sessão; proteção de captura é requerida antes de exibir o conteúdo. Arrays temporários são limpos quando possível, sem alegar apagamento garantido de strings/heap JavaScript. Para a criação inicial, o app grava primeiro uma cópia AEAD cifrada com a chave aleatória em armazenamento privado do aparelho. Se a gravação do livro for interrompida, o próximo desbloqueio valida essa cópia e conclui o commit; se não houver livro nem cópia, falha fechado sem criar um saldo vazio. A cópia temporária é removida após o commit, com nova tentativa em acessos futuros se a remoção falhar.

Backup lógico completo usa o provedor nativo OpenSSL de `react-native-quick-crypto`, AES-256-GCM e scrypt. O perfil de protótipo é N=131072/r=8/p=1, limite de memória 256 MiB; precisa de medição em aparelho e revisão. Formato, finalidade, versão e perfil são autenticados/validados; arquivos e payloads têm limite. A senha de recuperação é independente da chave do aparelho. Importação valida antes de confirmar substituição transacional. Seletores podem bloquear a sessão; o host exige novamente a senha antes de mostrar/restaurar o conteúdo selecionado. Compartilhamento usa arquivos temporários e tentativa de remoção ao terminar.

O navegador não abre perfis protegidos. O caminho normal no aparelho é criar ou desbloquear o cofre local; a criação inicial não pré-carrega dados financeiros. SQLCipher, biometria e backup exigem build nativo próprio; Expo Go não é prova de segurança. A disponibilidade do fluxo não substitui a POC em aparelho e a revisão humana antes de inserir dados reais.

## Arquivos principais para revisão

- `mobile/AppEntry.tsx`: escolha de modo, sessão, bloqueio e recuperação; `mobile/App.tsx` e `src/ui/FinanceWorkspace.tsx`: integração das telas/formulários.
- `mobile/src/domain/book*.ts`, `exact.ts`, `recurrences.ts`, `movements.ts` e `projections.ts`: comandos, invariantes e cálculos.
- `mobile/src/application/financeStore.ts` e `movementCsv.ts`: coordenação e intercâmbio.
- `mobile/src/persistence/bookRepository.ts`: schema, transações, conflitos e gate SQLCipher.
- `mobile/src/platform/pendingBook.ts`: recuperação cifrada se a criação do perfil for interrompida antes do primeiro commit.
- `mobile/src/security/envelope.ts` e `src/platform/vault.native.ts`, `nativeCrypto.ts`, `nativeProof.native.ts`: envelope, proteção de chave e prova em aparelho.
- `mobile/tests/`: regras, SQLite, backup, importação e interface; `.maestro/`: jornadas físicas preparadas.
- `mobile/app.json`, `package.json`/lockfile: módulos/plugins nativos, `expo-symbols` para ícones entre plataformas e ferramentas para revisão humana. AGENTS.md, CI, scripts de instalação e políticas de segurança não foram alterados.

## Evidências verificadas em 14/11/2026

| Verificação | Resultado e limite |
|---|---|
| `npm test` | 163 testes passaram: 113 Node e 50 de interface, incluindo alternância claro/escuro e migration v3 com rollback, início de vigência, seleção do projeto como categoria e encerramento com histórico preservado. |
| `npm run typecheck` e `npm run lint` | Passaram. |
| `./gradlew -PreactNativeArchitectures=x86_64 assembleDebug` | Passou com Expo development client 58.0.20; Metro carregou o app e a prova nativa. |
| `./gradlew -PreactNativeArchitectures=arm64-v8a,x86_64 assembleRelease` | Build atual com tema claro/escuro e migration v3 passou (72 MB) e assinatura APK v2 foi verificada; não foi instalado no AVD, aguardando revisão humana da migration. A versão anterior foi instalada após a revisão da v2. Certificado debug não serve como chave pessoal de instalação duradoura. |
| Manifesto do APK release | Conferido com `aapt`: não solicita `INTERNET` nem `ACCESS_LOCAL_NETWORK`; ainda contém `SYSTEM_ALERT_WINDOW`, `DETECT_SCREEN_CAPTURE` e permissões legadas de mídia/armazenamento, a revisar antes de uso prolongado. |
| Prova nativa de SQLCipher/backup | Passou no emulador: runtime SQLCipher, sem chave, chave incorreta, reabertura, backup em banco com chave diferente e adulteração. KDF levou ~1 segundo. Nenhum segredo financeiro foi usado. |
| Testes manuais | Biometria cancelada/alterada, interrupção, captura/seletor de apps, compartilhamento e recuperação em aparelho físico ainda pendentes. Maestro também não está instalado. |

## Evidências da implementação anterior — 04/11/2026

| Verificação | Resultado e limite |
|---|---|
| `npm test` | 141 testes: 99 Node e 42 interface. Positivos, negativos, bordas e regressões; sem testes ignorados. |
| SQLite sintético | Arquivo real fecha/reabre; FKs/centavos inteiros; falha SQL no meio causa rollback; conflito de revisão não publica dados; migração interrompida pode ser repetida. SQLite comum é laboratório de schema, não armazenamento do app. |
| Backup em Node | Senha independente, round-trip, vínculos/histórico; senha errada, adulteração, truncamento, formato/KDF/finalidade inválidos recusados. Não testa a biblioteca nativa. |
| `npm run typecheck` e `npm run lint` | Passaram sem desativar validações. |
| `npm run bundle:android` e `bundle:web` | Exportações Metro concluídas. São bundles JavaScript/Hermes, não APK nem teste de execução nativa. |
| Prebuild Android sem instalação | Concluído; `android/gradle.properties` contém `expo.sqlite.useSQLCipher=true` e nova arquitetura habilitada. Arquivos gerados são ignorados pelo Git. |
| `npm audit` | 33 avisos: 1 baixo e 32 moderados; zero altos/críticos. Ainda exige tratamento/revisão antes de distribuição. |

Foram aplicadas correções de dependências compatíveis com `npm audit fix --ignore-scripts`, sem `--force` e sem executar scripts de instalação. Avisos remanescentes incluem cadeias de `glob`, `minimatch` e `deepmerge`, principalmente ferramentas Expo/Metro/Jest/ESLint. As sugestões automáticas incluem downgrades incompatíveis de framework; não foram aplicadas silenciosamente. O prebuild também avisa React Native 0.88.0 versus patch recomendado 0.88.1 e ausência de `expo-system-ui` para estilo do sistema; compatibilidade final depende do build nativo.

## Verificações ainda obrigatórias

A validação atual foi em emulador x86_64, não em telefone físico. O APK inclui ABI ARM64 e x86_64, mas comportamento de Keystore/biometria, interrupções, proteção visual e recuperação precisam ser conferidos no aparelho real. A assinatura usa o debug keystore e deve ser trocada por uma chave pessoal protegida para instalação duradoura em telefone.

O botão de prova nativa usa bancos sintéticos isolados e segredos gerados em execução; verifica runtime SQLCipher, recusa sem chave/com chave diferente, reabertura, backup para outra chave e rejeição de adulteração. O fluxo Maestro correspondente está preparado, sem senha fixa. Ainda executar manualmente biometria cancelada/alterada, bloqueio e captura/seletor de apps, interrupção durante gravação/restauração, compartilhamento cancelado, recuperação após reinstalação e backup em **outro aparelho**. A restauração em segundo banco na mesma prova não substitui esse último caso.

Antes de dados reais: revisar segurança, dependências/plugins, permissões remanescentes no manifesto (`SYSTEM_ALERT_WINDOW`, `DETECT_SCREEN_CAPTURE` e permissões de mídia legadas), migração inicial, pagamentos e cancelamentos em lote com uma pessoa, conforme AGENTS.md e docs/17; medir tempo/memória do KDF em aparelho e resolver os problemas que essa validação revelar. Não há certificação independente ou revisão humana concluída nesta entrega.

## Referências de API usadas

- [Expo SQLite e SQLCipher](https://docs.expo.dev/versions/latest/sdk/sqlite/#sqlcipher): configuração nativa e limitações de plataforma.
- [SQLCipher API](https://www.zetetic.net/sqlcipher/sqlcipher-api/): chave e verificação do runtime.
- [Expo SecureStore](https://docs.expo.dev/versions/v58.0.0/sdk/securestore/): proteção/autenticação do material e invalidação biométrica.
- [Quick Crypto](https://github.com/margelo/react-native-quick-crypto) e [introdução oficial](https://crypto.margelo.com/docs/introduction/quick-start): provedor nativo; APIs conferidas também no pacote instalado.

O desbloqueio biométrico apresenta mensagens separadas para falha na autenticação, ausência do material protegido, falha posterior ao abrir o cofre e falha na proteção da tela. A mensagem não identifica a causa nativa exata de uma autenticação recusada; a sessão continua bloqueada e a senha local permanece como alternativa. O fluxo depende de validação nativa após reiniciar, inclusive biometria inválida ou alterada.

O mês de abertura registrado no perfil é uma referência inicial: registros retroativos sem conta ou restaurações validadas podem alterar o mês do livro. O desbloqueio valida a chave, a integridade e as regras do livro sem exigir que esses meses permaneçam iguais; não reescreve datas ou saldos ao abrir.
