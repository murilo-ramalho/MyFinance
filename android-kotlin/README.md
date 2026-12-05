# Migração Android nativo — trabalho em andamento

Este diretório ainda não contém um aplicativo utilizável. O domínio está sendo portado isoladamente a partir de `mobile/src/domain`; nenhum arquivo do cofre ou aplicativo instalado é acessado por estes testes. O plano completo e os critérios de aceite estão em [docs/21](../docs/21-migracao-kotlin-android.md).

## Build Android isolado

O projeto Gradle em `android-kotlin/` compila uma tela Compose de desenvolvimento com identificador `br.com.myfinance.kotlin.isolated`, separado do app existente. Ela não acessa dados financeiros. O manifest mesclado do build verificado não contém `INTERNET`; a compilação pode precisar baixar dependências para o computador. Para compilar, use Gradle 9.4.1, JDK 17 ou superior e o Android SDK 37:

```sh
gradle --project-dir android-kotlin :app:assembleDebug
```

O APK fica em `android-kotlin/app/build/outputs/apk/debug/app-debug.apk`. A versão mínima provisória é Android 8 (API 26), por uso de `java.time`; a compatibilidade com versões anteriores permanece uma decisão e precisa de validação. Dependências e configurações nativas da versão final exigem revisão humana conforme `AGENTS.md`.

### Prova SQLCipher de desenvolvimento

Em 05/12/2026, o APK debug foi executado em uma cópia temporária somente para leitura do AVD Android 37, com pacote separado. A atividade `CipherProofActivity`, exclusiva de debug, criou um banco sintético temporário, conferiu `cipher_version` e chaves estrangeiras, validou rollback e reabertura, e recusou abertura sem chave ou com chave incorreta. O resultado apresentado foi `SQLCIPHER_PROOF_PASSED`; o emulador temporário foi encerrado. A prova usa [SQLCipher para Android 4.21.0](https://www.zetetic.net/sqlcipher/sqlcipher-for-android-community/) somente em debug.

O teste também executa, nesse banco cifrado temporário, comandos de criação das versões 1–3 e gravação de um livro fictício capturados diretamente do repositório TypeScript. Confere todas as tabelas, metadados, registros, vínculos, auditoria e requisições após fechar e reabrir. A amostra pode ser regenerada com `node --experimental-strip-types android-kotlin/compatibility/generate-schema-fixture.mjs`; gerar novamente produziu arquivo idêntico. Trata-se de uma amostra sintética, não de cobertura completa dos tipos de registro.

O leitor `LegacySnapshotReader`, restrito ao build de depuração, reconstrói o livro da amostra sem modificar o banco e compara seus campos com a referência. A prova no emulador também verificou que uma versão futura é recusada. O retorno é explicitamente não validado; não deve ser usado como livro ativo antes da validação integral das regras e vínculos no domínio Kotlin.

As verificações parciais `BookStructureChecks` comparam versão, mês inicial, limites da margem, IDs, solicitações, auditoria, movimentos simples e suas referências, contas, categorias, projetos e cartões. Vinte e nove casos sintéticos foram avaliados no Android contra o resultado da validação TypeScript, incluindo duplicidade, datas inválidas, vínculos inexistentes e campos ausentes. São verificações parciais: ainda não validam operações compostas, pagamentos, reembolsos, estoque ou outros invariantes financeiros.

O tratamento padrão de corrupção da biblioteca pode remover arquivos; a prova fornece um `DatabaseErrorHandler` que não apaga o banco ao receber chave incorreta. Isso deve ser mantido e revisado na futura implementação real. A prova não abre um arquivo de banco produzido pelo Expo, não implementa migrations Kotlin, não valida livros completos nem comprova a recuperação do cofre existente. A cifra e a compatibilidade precisam ser verificadas de ponta a ponta e aprovadas antes de usar dados pessoais.

## Comparação do domínio

Com Node compatível com `--experimental-strip-types`, JDK e o compilador Kotlin instalado, execute a partir da raiz do repositório (ajuste o caminho de `kotlinc`):

```sh
/opt/android-studio/plugins/Kotlin/kotlinc/bin/kotlinc android-kotlin/domain/src/main/kotlin/br/com/myfinance/domain/*.kt android-kotlin/domain/src/test/kotlin/br/com/myfinance/domain/ParityRunner.kt -include-runtime -d /tmp/myfinance-parity.jar
node --experimental-strip-types android-kotlin/domain/parity.test.mjs generate /tmp/myfinance-parity-input
java -jar /tmp/myfinance-parity.jar < /tmp/myfinance-parity-input > /tmp/myfinance-parity-output
node --experimental-strip-types android-kotlin/domain/parity.test.mjs verify /tmp/myfinance-parity-output
```

Os dados são sintéticos. O teste compara dinheiro, quantidades, arredondamento, rateios, datas, saldos mensais, disponível seguro, renda anual, projeções e expansão de séries com a implementação TypeScript, incluindo retroatividade, horários desconhecidos, transferências, pendências vencidas, meses curtos, exceções e dados inválidos. As previsões simples também são verificadas com datas de fato e pagamento distintas. Há uma exceção documentada no teste: na fronteira de precisão segura, a apresentação TypeScript divide centavos usando ponto flutuante e pode exibir um centavo diferente; o Kotlin apresenta o valor inteiro exato. Isso não altera registros existentes.

A execução na JVM não substitui testes Android. A disponibilidade de `java.time` nas versões Android suportadas ainda precisa ser definida na configuração nativa. A interface, domínio restante, SQLCipher, autenticação, backup, interoperabilidade e transição dos dados seguem pendentes. Segurança e migrações requerem revisão humana antes de aplicação ao cofre pessoal.

## Prova isolada do envelope legado

`compatibility/` contém uma prova de abertura do envelope v1 com Gson 2.13.2, scrypt da Bouncy Castle 1.79 e AES-GCM da plataforma Java. Ela não está ligada ao aplicativo nem grava ou restaura dados. A abertura autenticada não valida o livro: é necessário portar a validação completa e implementar restauração transacional antes de utilizá-la. A integração no Android, o uso de memória do scrypt no aparelho e as bibliotecas precisam de testes nativos e revisão humana.

Para reproduzir a prova JVM com os JARs das bibliotecas já disponíveis, ajuste os caminhos abaixo e execute da raiz. As senhas de teste são aleatórias e trafegam somente pela memória e pelo stdin entre processos; não são impressas ou gravadas em arquivos:

```sh
GSON_JAR=/caminho/gson-2.13.2.jar
BC_JAR=/caminho/bcprov-jdk18on-1.79.jar
kotlinc android-kotlin/compatibility/src/main/kotlin/br/com/myfinance/compatibility/LegacyEnvelope.kt android-kotlin/compatibility/src/test/kotlin/br/com/myfinance/compatibility/EnvelopeProof.kt -cp "$GSON_JAR:$BC_JAR" -include-runtime -d /tmp/myfinance-envelope-proof.jar
MYFINANCE_PROOF_CLASSPATH="/tmp/myfinance-envelope-proof.jar:$GSON_JAR:$BC_JAR" node --experimental-strip-types android-kotlin/compatibility/envelope-proof.mjs
```

A prova compara um livro fictício cifrado pelo TypeScript com o resultado Kotlin e verifica senha errada, adulterações, versão, finalidade, truncamento e chaves JSON duplicadas. A recusa de chaves duplicadas é uma validação mais estrita para entrada não confiável; backups gerados pelo app atual não contêm essas chaves duplicadas.
