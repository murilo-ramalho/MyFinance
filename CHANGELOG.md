# Changelog da especificação

## Perfil e identidade visual — 14/11/2026

- Nova aba Perfil com nome de exibição, usuário local, atalhos de segurança/backup e ação para sair bloqueando a sessão.
- O nome de exibição é uma preferência do livro cifrado, validada e auditada. O identificador de acesso permanece inalterado; não há migration de coluna SQLite.
- Paleta compartilhada aplicada à navegação, formulários, telas de acesso, cartões e modais; barra inferior ajustada para cinco abas.
- Alternância de tema claro/escuro ao lado do «+», com preferência local; cartões, navegação, Organizar e formulários acompanham o tema. O cartão de identidade fica claro no tema claro.
- Verificação atual: 163 testes passaram (113 Node, 50 interface), além de typecheck e lint.
- APK da versão anterior com Perfil foi aberto no AVD após a revisão da migration v2; o APK atual com tema claro/escuro e migration v3 foi compilado (72 MB) e assinatura v2 verificada, mas ainda não foi instalado.
- Cabeçalho da tela inicial Android ganhou 14 dp de margem superior; APK recompilado e atualizado no AVD.
- Formulário de movimento usa Projeto como categoria (sem seletor separado), mostra Crédito e permite cadastrar o cartão no próprio registro. Lista agora mostra a categoria junto da forma de pagamento.
- Filtros de movimentação (situação, tipo, descrição e ordem) foram agrupados no botão «Filtrar» com folha de aplicação e limpeza.
- Projetos nomeados aparecem como categorias de tipo Projeto, com início da vigência e encerramento auditado; a migration v3 preserva datas desconhecidas dos registros antigos.
- Cada migration SQLite fica em `mobile/src/persistence/migrations/vN.ts`; a migration v3 não altera v1/v2 e aguarda revisão antes de aplicar no AVD. O schema atual passa a v3.

## Categorias, formas de pagamento e caixa físico — 14/11/2026

- Perfil local inclui tipos de categoria Projeto, Imprevisto, Lazer (saideira), Recorrente e Extra. Projeto nomeado aparece no seletor de categoria e mantém seu vínculo para fluxo/custos; migration v3 acrescenta datas de vigência sem trocar IDs ou movimentos existentes.
- Um seletor único de movimentação substitui o seletor duplicado de tipo de dinheiro: débito, Pix, transferência, dinheiro físico e cartões cadastrados; entradas incluem Pix, transferência, outro digital e dinheiro físico.
- Dinheiro físico continua compondo o saldo consolidado e ganha rótulo/subtotal separado. Pagamentos reais guardam a forma usada; forma digital não duplica o efeito no caixa.
- Exportação CSV inclui forma de pagamento e importação continua aceitando o cabeçalho anterior.
- Migration SQLite v2 testada em banco sintético com rollback e preservação de vínculos. Não aplicada ao banco do emulador; revisão humana obrigatória antes de desbloquear/atualizar esse banco.
- Verificação após a mudança de categorias e formas: 155 testes passaram (110 Node, 45 interface), além de typecheck e lint.
- APK release ARM64+x86_64 compilado e assinatura verificada em `mobile/android/app/build/outputs/apk/release/app-release.apk`; não instalado no emulador antes da revisão da migration.

## Persistência incremental e migrations — 14/11/2026

- Perfil local começa sem conta financeira nem saldo de abertura; entradas e saídas sem conta individual formam o saldo consolidado. O histórico vazio exibe saldo zero e orienta o primeiro registro.
- Reservas podem proteger o caixa geral sem criar conta individual; o caixa diário passa a iniciar pelo saldo consolidado registrado.
- Adicionada `expo-symbols` compatível com o SDK 58; a navegação e a ação de adicionar usam símbolos nativos com rótulos acessíveis.
- Formulários e detalhes ganharam botão `×` no topo para fechar sem salvar, com rótulos acessíveis.
- Comandos financeiros passaram a gravar somente as linhas alteradas, mantendo auditoria, idempotência e revisão na mesma transação. Criação e restauração continuam atômicas.
- A inicialização passou a aplicar migrations SQLite numeradas e transacionais; o framework foi introduzido na v1, e a v2 atual acrescenta as categorias padrão (detalhada acima).
- Contagem corrigida e verificada: 150 testes (106 Node e 44 interface), todos passaram nesta sessão. Foram adicionados testes de escrita incremental, rollback, recuperação do livro inicial interrompido, saldo/projeção sem conta individual e fechamento pelo `×`.
- Build Android release ARM64+x86_64 passou e abriu no emulador; o manifesto não solicita `INTERNET` nem `ACCESS_LOCAL_NETWORK`. A prova nativa no emulador validou SQLCipher, chave incorreta/ausente, reabertura e backup adulterado; biometria e interrupções ainda precisam de revisão manual. O APK usa assinatura de debug e não serve para distribuição.

## Registros locais e operações — 04/11/2026

- Aba Organizar com operações/parcelas, pagamentos parciais, faturas, estornos e reembolsos vinculados, contas, reservas, transferências, aquisições, categorias e orçamentos.
- Recorrências limitadas, exceções, alcance de alterações/cancelamentos e execução efetiva; dias inexistentes usam o último dia do mês, conforme escolha do usuário.
- Estoque com quantidade exata e custos de produção informados manualmente; investimentos e ferramentas sem duplicação de caixa. Nenhuma integração bancária.
- Agregado auditável/idempotente com persistência SQLite transacional, FKs, conflito de revisão, migração inicial e rollback.
- Modo nativo de validação com SQLCipher fail-closed, proteção de chave, senha/biometria e backup autenticado portátil; demonstração em memória isolada. CSV com prévia e validação, separado do backup.
- 141 testes locais (99 domínio/aplicação/persistência/backup/CSV e 42 interface); typecheck, lint e exportações JavaScript. POC em aparelho, APK e revisão humana continuam pendentes; ver docs/20.

## Revisão do shell — 04/11/2026

- Analisadas as três novas documentações e registrada a matriz de inconsistências/cobertura em `docs/19-revisao-consistencia.md`.
- Recálculo retroativo do caixa e das projeções, base estável na virada do mês e manutenção de pendências vencidas na projeção.
- Revisões antes/depois e idempotência no armazenamento em memória utilizado pelo app, sem persistência durável.
- Validação de moeda/estado/direção/datas, bloqueio de pagamentos futuros, preservação de datas desconhecidas e primeira insuficiência distinta do menor saldo.
- Testes ampliados de unidade, regras, armazenamento em memória e interface. SQLCipher, migrações, autenticação e backup continuam sujeitos à POC nativa.

## v2.0 — 23/10/2026

- Formalizada a lista de movimentações por data/hora e filtro padrão do mês atual.
- Início mostra mês atual e próximo consecutivamente, saldos transmitidos e negativos.
- Estornos, reembolsos integrais/parciais, recebíveis pendentes, cancelamentos e ações sobre registros existentes.
- Recorrências limitadas, condicionais, pós-execução, exceções individuais, alcance das alterações e segurança de cancelamento de financiamentos.
- Pagamento antecipado/atrasado separado do vencimento e da data econômica.
- Vendas ocasionais, custos de produção e não duplicação de caixa, exemplo da planilha e fixtures de cálculos.
- Revisão de regras, testes, AGENTS.md, UML e controles de segurança para agentes.

## v1.0 — 23/10/2026

- Especificação inicial de produto, tecnologia, arquitetura, segurança, backup, UX, testes e 8 diagramas.
