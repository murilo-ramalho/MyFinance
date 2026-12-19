# myFinance — Gestão financeira pessoal local (v2.0)

> **Documentação principal:** revisada em 14/11/2026; plano Kotlin e aceite Android atualizados em 17/12/2026. **Estado:** implementação local para validação, com demonstração em memória e modo nativo SQLCipher, autenticação e backup cifrado. Usar dados fictícios até concluir revisão humana de segurança, migrações e pagamentos e as verificações pendentes em telefone físico.

**Objetivo:** saber quanto pode realmente gastar, isolando reservas e investimentos, mantendo previsão de custos/receitas, saldos diários e mensais, patrimônio e custos/rendimentos por projeto. Aplicativo mobile **offline-first**, **sem backend/API**, monólito modular em camadas sem rigidez excessiva, SQLite com SQLCipher e backup criptografado portátil.

## Decisões de produto v2

1. **Início:** por padrão apresenta mês **atual e próximo** em sequência: saldo herdado + entradas − saídas = saldo transmitido, menor saldo diário, e indicador «disponível seguro» separado.
2. **Movimentações:** lista cronológica com filtro inicial **mês atual**, incluindo realizadas, compromissos e previsões, hora opcional e identificação do estado. Toque abre detalhes e ações.
3. **Registro único:** o mesmo formulário cria/edita passado, presente ou futuro, com defaults sensatos só na criação, pagamento e data de compra independentes, campos e modelos personalizáveis.
4. **Retroatividade:** corrigir registros antigos atualiza saldos passados até hoje e projeções futuras, inclusive negativos, conservando trilha de alterações.
5. **Ações:** pagamento parcial/antecipado/atrasado, estorno/reembolso total ou parcial, reembolso a receber, adiar, dispensar obrigação e cancelar previsão. Fato original pago não desaparece.
6. **Séries de recorrência:** calendário limitado (ex.: dia 2 até jan/2027), quantidade, indefinido, intervalo desde execução/condição, ocorrência excepcional e alterações «esta», «esta e próximas», «todas pendentes» ou «regra inteira»; preservar pagamentos anteriores.
7. **Projetos e renda:** cada projeto nomeado também é uma categoria do tipo Projeto; recebe data inicial de vigência, pode ser encerrado e organiza o histórico sem criar fluxo de caixa extra. Inclui receita esporádica, impressão 3D, custo produtivo informado manualmente sem novo pagamento, estoque, ferramentas, investimentos, rentabilidade e relatórios curtos. A planilha é amostra de regras, não layout obrigatório.
8. **Livro sem abertura presumida:** criar o perfil local não pede conta financeira nem saldo de abertura. O saldo nasce dos eventos registrados; contas individuais podem ser acrescentadas depois para separar localizações.
9. **Segurança:** nome/senha local ou biometria ligada à chave criptográfica; SQLCipher verificado em build nativo; backup portátil cifrado; segurança de agentes auditada.

## Documentos

| ID | Arquivo | Assunto |
|---|---|---|
| 01 | [Visão e escopo](docs/01-visao-e-escopo.md) | requisitos |
| 02 | [Regras de negócio](docs/02-regras-de-negocio.md) | invariantes RN-001–RN-110 |
| 03 | [Dados](docs/03-modelo-de-dados.md) | modelo lógico |
| 04 | [Arquitetura](docs/04-arquitetura-e-tecnologias.md) | tecnologias e organização |
| 05 | [Telas e UX](docs/05-interfaces-e-ux.md) | interface simplificada |
| 06 | [Segurança](docs/06-seguranca.md) | criptografia, autenticação, ameaças |
| 07 | [Backup](docs/07-backup-e-intercambio.md) | importação/restauração |
| 08 | [Testes](docs/08-testes-e-aceite.md) | CT-001–CT-288 (CT-133/136 recusa biométrica e recuperação local; CT-139 round-trip completo entre AVDs; CT-140/141 cobertura e paridade dos comandos; CT-142 UI compacta e persistência; CT-143 versão futura sem alteração; CT-144/145 rollback byte a byte das migrations; CT-146 cancelamento de série atômico; CT-147 compra de estoque atômica; CT-148 parser biométrico estrito; CT-149 biometria positiva/invalidação; CT-150 cancelamento do prompt e recuperação local; CT-151 retry idempotente de série; CT-152 jornada UI completa em 720×1280; CT-153 repetição idempotente de regra simples; CT-154 jornada de fatura e persistência; CT-155 religação de regra simples órfã; CT-156 reembolso no limite inteiro seguro; CT-157 importação de lote idempotente e atômica; CT-158 replay SQLCipher de todos os 43 comandos; CT-159 recusa de exceção em ocorrência paga; CT-160 paridade positiva e negativa dos 43 comandos; CT-161 rollback de liquidação com falha no commit; CT-162 rollback de fatura composta; CT-163 rollback de cancelamento de parcelas em lote; CT-164 rollback de lote importado após falha no último registro; CT-165 rollback de registros importados após falha na auditoria; CT-166 recusa SQLCipher de gravação com revisão obsoleta; CT-167 aceita o limite de 10.000 importações distintas; CT-168 limite de 1.200 parcelas por operação em TypeScript/SQLCipher; CT-169 paridade de payloads idempotentes e rejeição de retries alterados; CT-170 rejeição de payload alterado em 53 retries SQLCipher; CT-171 retry idempotente idêntico nos 53 passos SQLCipher; CT-172 retry de série após encerrar projeto e preservação da vigência; CT-173 retry tardio em todos os comandos SQLCipher; CT-174 rollback SQLCipher byte a byte ao falhar gravação de série; CT-175 atualização Kotlin v1→v2 com cofre sintético preservado; CT-176 rollback SQLCipher da criação parcelada após falha na segunda obrigação; CT-177 rollback SQLCipher após falha na liquidação inicial da operação parcelada; CT-178 rollback de conversão de aquisição planejada após falha na gravação do plano; CT-179 rollback SQLCipher da revisão parcelada após falha na segunda obrigação; CT-180 rejeição de meses finais inválidos na repetição sem mutação SQLCipher; CT-181 validação do manifesto release isolado sem permissão INTERNET; CT-182 prévia de cancelamento de recorrência no domínio; CT-183 agregações de operação no domínio; CT-184 suíte TypeScript revalidada; CT-185 limite inteiro seguro nas consultas SQLCipher; CT-186 limites diários/mensais de caixa persistidos e validados no SQLCipher; CT-187 alvos release/lint e política do manifesto revalidados; CT-188 atualização sintética v1→v2 com o código atual; CT-189 limite de caixa consolidado entre contas em TypeScript e SQLCipher; CT-190 valida agregados financeiros antes da gravação; CT-191 cobre as quatro rotas de commit e rejeição de backup inseguro; CT-192 valida o horizonte completo de até 36 meses antes de gravar série simples; CT-193 rollback atômico de exceção em recorrência materializada; CT-194 round-trip completo do backup cifrado depois de reinício; CT-195 upgrade Kotlin v1→v2 revalidado com cofre sintético; CT-196 jornada UI em 720×1280, calendário, recorrência até 36 meses e persistência; CT-197 preserva quatro pagamentos ao dispensar oito parcelas; CT-198 confirma crédito no cartão e pagamentos parciais/finais de fatura; CT-199 revalida biometria, cancelamento do prompt e recuperação local; CT-200 revalida a suíte TypeScript, builds Android e políticas de comandos/backup/manifesto; CT-201 repete paridade Kotlin/TypeScript e prova SQLCipher ampla; CT-202 reconcilia previsão e realizado com persistência SQLite/SQLCipher; CT-203 prova falha fechada sem libsqlcipher nativa; CT-204 confere a árvore de acessibilidade com TalkBack; CT-205 rollback de ocorrência recorrente ao falhar a gravação da obrigação; CT-206 pagamento antecipado corrigido e reembolso parcial persistido; CT-207 atualização v1→v2 com registro sintético preservado; CT-208 preservação integral da fixture após upgrade v1→v2; CT-209 horizonte seguro baseado somente em recebimentos elegíveis; CT-210 projeção de provento por ativo e recebimento efetivo; CT-211 migration v4 aditiva compatível com backups anteriores; CT-212 rollback atômico de provento recebido; CT-213 jornada UI de provento com persistência; CT-214 projeção de receita anual externa sem proventos; CT-215 faixa anual acessível no Início Kotlin; CT-216 navegação com TalkBack e estado selecionado; CT-217 matriz SQLCipher atualizada para 44 comandos; CT-218 rollback e retry de recebimento de reembolso; CT-219 revalidação de paridade, envelope, SQLCipher e TalkBack; CT-220 jornada completa da UI em 720×1280 e persistência; CT-221 limites arquiteturais de domínio e UI; CT-222 reembolso persistido em conta destino distinta; CT-223 devolução de venda recebida em outra conta, persistida em SQLite/SQLCipher; CT-224 rollback atômico da auditoria no recebimento da devolução; CT-225 cancelar venda a receber sem saída fictícia; CT-226 cancelamento pela UI e persistência após reabertura; CT-227 preserva recebimento parcial ao cancelar saldo pendente; CT-228 rollback do cancelamento parcial em falha de auditoria; CT-229 devolução explícita após cancelar o saldo pendente e recusa de excesso; CT-230 persistência SQLite do cancelamento e proteção contra apagar reembolso recebido; CT-231 rollback de falha de auditoria, retry e reabertura SQLCipher; CT-232 ordem de recorrência com exceção de data e próxima entrada persistida; CT-233 limite civil de recorrências diárias/mensais e fim de série sem erro; CT-234 revalidação de testes, AVD e release; CT-235 recorrência mensal até o limite civil em índice alto, persistida em SQLCipher; CT-236 regra após conclusão no limite civil, persistida em SQLCipher; CT-237 paridade gerada de regras após conclusão até o limite civil; CT-238 elegibilidade de reembolso após corrigir pagamento, persistida em SQLite/SQLCipher; CT-239 paridade estado a estado de 63 transições e 44 rejeições entre TypeScript/Kotlin; CT-240 rollback byte a byte/retry da correção após falha de auditoria; CT-241 paridade da rejeição com reembolsos recebidos e pendentes; CT-242 revalidação do APK release isolado e manifesto; CT-243 testes, build e SQLCipher revalidados; UI incompleta por lentidão; CT-244 otimização do runner e smoke completo 720×1280 aprovado; CT-245 pagamento parcial, reagendamento, reembolso e quitação tardia com paridade SQLCipher; CT-246 limite civil e paridade de recorrências pós-conclusão; CT-247 cancelamento de recebível pela UI e persistência; CT-248 reserva geral preservada em transferência entre contas; CT-249 compra de estoque paga sem nova saída ao consumir/materializar custo; CT-250 revalidação do APK release e manifesto; CT-251 jornada completa da UI, calendário, recorrência e persistência no AVD; CT-252 reabertura SQLite de compra/consumo de estoque sem caixa duplicado; CT-253 provento recebido e persistência SQLite das projeções restantes; CT-254 rollback byte a byte e retry da quitação parcial de estoque SQLCipher; CT-255 transferência manual permitida com reserva vinculada preservada; CT-256 fluxo visual de transferência e reserva após reinício no AVD; CT-257 suíte de revalidação TypeScript, paridade, builds/lints e smokes SQLCipher/UI; CT-258 sequência de transferência com reserva e pagamento na conta destino persistida em SQLCipher; CT-259 rollback atômico da transferência com retry idempotente; CT-260 paridade Kotlin/TypeScript estado a estado em 81 transições positivas e 44 rejeições; CT-261 saldo negativo após transferência com reserva, persistido em SQLite/SQLCipher; CT-262 valida saldo negativo e reserva pela UI após reinícios; CT-263 rejeita overflow de caixa por conta; CT-264 rejeita overflow positivo/negativo de investimento em transferências com caixa; CT-265/266 registram transferências manuais caixa↔investimento sem alterar patrimônio líquido; CT-267 valida 83 transições positivas e 44 rejeições com as duas direções na paridade SQLCipher; CT-268 reproduz as fixtures canônicas de orçamento, produção e reembolso no SQLite após reabertura; CT-269 verifica as mesmas amostras na paridade Kotlin/SQLCipher e no resumo visual de produção; CT-270 valida os fechamentos de outubro/novembro no SQLCipher; CT-271 confere os resumos mensais Kotlin depois de reabrir o SQLCipher; CT-272 confirma os ícones adaptativo/monocromático no APK nativo; CT-273 limita profundidade do parser de backup e rejeita JSON com aninhamento excessivo; CT-274 passa a jornada Compose completa em 720×1280 com filtro inclusivo e persistência; CT-275 transfere manualmente de conta com reserva para investimento, preservando reserva e patrimônio em SQLite/SQLCipher; CT-276 valida pela UI Compose o disponível −R$ 150,00 com reserva e R$ 150,00 após liberá-la, persistindo após reinícios; CT-277 amplia a paridade SQLCipher para 107 transições positivas e 44 rejeições com reserva, investimento e origem negativa; CT-278 revalida testes, migrações v1–v4, recusas e builds debug/release; CT-279 estabiliza o IME entre smokes e revalida UI, reservas e SQLCipher; CT-280 inventaria a assinatura e a configuração do pacote Expo de teste no AVD; CT-281 fecha a matriz estática de esquema/SQLCipher e confirma registros manuais sem integração bancária; CT-282 registra que só há imagem Android 37 e a API mínima 26 segue sem prova de runtime; CT-283 revalida UI/SQLCipher/manifesto, testes/builds/lints no AVD; CT-284 confere semântica TalkBack nas abas e campos; CT-285 repete round-trip do backup sintético TypeScript↔Kotlin após reinício; CT-286 confirma biometria positiva, invalidação e recuperação local no AVD; CT-287 recusa backup adulterado sem prévia nem perfil; CT-288 valida senha errada/correta, restore e persistência após reinício) |
| 09 | [Roadmap](docs/09-roadmap.md) | implementação incremental |
| 10 | [ADRs](docs/10-adrs.md) | decisões e pontos abertos |
| 11 | [Referências](docs/11-referencias.md) | fontes oficiais |
| 12 | [UML](docs/12-diagramas.md) | índice dos 15 diagramas PlantUML |
| 13 | [Lista de movimentações](docs/13-movimentacoes-e-lista.md) | datas, horas, filtros, fechamento |
| 14 | [Estornos e cancelamentos](docs/14-acoes-estornos-cancelamentos.md) | ações e reversões |
| 15 | [Recorrências e séries](docs/15-recorrencias-condicionais-series.md) | regra e exceções |
| 16 | [Exemplos da planilha](docs/16-exemplos-planilha-e-calculos.md) | cálculos e interpretação |
| 17 | [Ameaças em desenvolvimento com IA](docs/17-ameacas-agentes-e-auditoria.md) | auditoria para agentes |
| 18 | [Fixtures JSON](docs/18-cenarios-de-aceite.json) | exemplos matemáticos testáveis |
| 19 | [Revisão de consistência](docs/19-revisao-consistencia.md) | novas especificações, correções, cobertura e pendências |
| 20 | [Implementação dos registros locais](docs/20-implementacao-registros-locais.md) | módulos, decisões do usuário, validação e limitações nativas |
| 21 | [Migração para Kotlin e Android nativo](docs/21-migracao-kotlin-android.md) | mapeamento, preservação do cofre e etapas de migração |

Também incluídos: [AGENTS.md](AGENTS.md), [CHANGELOG.md](CHANGELOG.md), `diagramas/*.puml`, [protótipo HTML](prototipo/index.html) e `ESPECIFICACAO_COMPLETA.md`.

## Invariantes de maior risco

- Reserva não é dinheiro novo; transferência não é receita ou despesa.
- Compra no cartão, obrigação, pagamento e fatura não devem gerar despesa bancária duplicada.
- Custo de filamento **consumido** não cria outra saída de caixa se foi adquirido antes.
- Pular uma compra **voluntária** não equivale a perdoar uma parcela de financiamento.
- Cancelar contrato **no aplicativo** não cancela o contrato com uma instituição.
- Reembolso esperado não aumenta caixa até entrar efetivamente.
- Dados importados sem horário permanecem sem horário; operações semelhantes não são automaticamente duplicatas. «LETREIRO» e «ZOKI» são duas vendas distintas.

## Implementação

O [aplicativo mobile](mobile/README.md) tem Início, Movimentações, Visões, Organizar e Perfil. Perfil reúne a identidade local, edição do nome de exibição, segurança e backup. O botão ao lado do «+» alterna o tema claro/escuro e mantém a escolha no aparelho. Organizar contém compras, parcelas, pagamentos parciais e correções, faturas, reembolsos vinculados, contas, transferências, reservas, aquisições, recorrências e exceções, categorias tipadas, orçamentos, estoque, custos manuais de produção, investimentos, ferramentas, caixa diário e histórico. Os registros distinguem débito, Pix, transferência, dinheiro físico e cartões cadastrados; dinheiro físico compõe o saldo consolidado e tem subtotal próprio. Tudo é registro manual; não há integração bancária ou transação externa.

O domínio usa centavos inteiros, quantidades exatas e comandos atômicos/idempotentes. O modo nativo usa repositório transacional com FKs, verificação SQLCipher antes de acessar dados, chave protegida por senha/biometria e backup autenticado portátil. O navegador oferece somente demonstração em memória. CSV é relatório sem cifra e não substitui o backup completo.

## Rodar e atualizar no emulador do Android Studio

Instale Node.js 22.13 ou mais recente, npm, Android Studio com Android SDK/Platform Tools e um JDK. Se o Gradle informar `SDK location not found`, configure o caminho exibido em **Android Studio → Settings → Languages & Frameworks → Android SDK**. No Linux, com o SDK no caminho padrão, prepare o terminal assim (ajuste o caminho se necessário):

```sh
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
```

Também é possível definir `sdk.dir=/caminho/para/Android/Sdk` em `mobile/android/local.properties`; esse arquivo é local e ignorado pelo Git. No Android Studio, abra **Tools → Device Manager** e inicie um AVD. Confirme que o `adb` o reconhece:

```sh
adb devices
```

Na primeira execução, ou depois de alterar dependências/configuração nativa, gere e instale o development build próprio (Expo Go não inclui SQLCipher):

```sh
cd mobile
npm ci --ignore-scripts
node scripts/expo.mjs prebuild --platform android --no-install
node scripts/expo.mjs run:android
```

Para alterações somente em JavaScript/TypeScript, com o development build já instalado, inicie o Metro e abra o app no AVD:

```sh
cd mobile
npm run android
```

O Fast Refresh aplica alterações de interface e lógica enquanto o Metro está ativo. Alterações em módulos nativos, plugins ou configuração do app exigem repetir `prebuild` e `run:android`.

Para criar e instalar um APK release local no emulador:

```sh
cd mobile/android
./gradlew --no-daemon -PreactNativeArchitectures=arm64-v8a,x86_64 assembleRelease
adb devices
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell monkey -p com.myfinance.mobiletest 1
```

`adb install -r` atualiza o app mantendo os dados quando pacote e assinatura são compatíveis. Não desinstale o app se precisar preservar o cofre local. O release local usa assinatura de debug e serve para validação pessoal, não distribuição. A migration v2 foi revisada anteriormente; a migration v3, que acrescenta vigência aos projetos, aguarda revisão humana antes de ser aplicada ao cofre pessoal no AVD. Migrations ficam cada uma em seu próprio arquivo numerado; veja [docs/20](docs/20-implementacao-registros-locais.md).

Testes locais cobrem regras, persistência SQLite sintética, rollback, backup e interface. A **POC nativa de segurança** e a revisão humana continuam obrigatórias antes de dados reais: build/aparelho com SQLCipher, biometria, bloqueio, interrupções e recuperação em outro dispositivo. A matriz e as evidências estão em [20 — Implementação dos registros locais](docs/20-implementacao-registros-locais.md). Não há APK validado para distribuição nesta entrega.
