# 07 — Backup, restauração e importação/exportação

## Princípios

- O backup precisa continuar recuperável **sem o aparelho original**.
- Proteção de banco em repouso e proteção de exportação são **independentes**.
- O arquivo exportado contém tudo necessário para reconstrução, exceto o segredo de recuperação conhecido pelo usuário; jamais incluir DEK sem proteção.
- Formato versionado e documentado; nenhum dado real é enviado automaticamente a servidores do projeto.

## Formato proposto `.cofrebackup` (design lógico)

```text
[HEADER mínimo: magic + versão + salt KDF + parâmetros + nonce]
[PAYLOAD: AEAD_encrypt(backup_key, versão de dados + manifesto + DB consistente + anexos)]
[TAG de autenticação do AEAD]
```

Usar implementação auditada e testada de AEAD (por exemplo AES-256-GCM), chave derivada da **senha de backup independente da senha de login** com Argon2id/scrypt. Cabeçalho e metadados não secretos devem ser autenticados como AAD. Não gerar nonces repetidos sob a mesma chave; cada exportação com salt/nonce novos. Não inventar criptografia artesanal ou biblioteca customizada JS.

O “DB consistente” pode ser snapshot via SQLite Backup API ou mecanismo validado de SQLCipher, **não** simples cópia de arquivo em escrita ativa. Validar se snapshot mantém cifragem e se integração expõe dados temporários; se exportar DB plaintext intermediário, ele é risco grave e precisa ser evitado ou contido em memória/ambiente nativo protegido com remoção verificável, preferindo nunca criá-lo.

## Exportação segura

1. Reautenticação para exportar, definir/confirmar senha de recuperação e checar espaço.
2. Criar snapshot consistente e validado.
3. Empacotar dados necessários e cifrar com senha de backup independente.
4. Validar checksum/autenticação, tamanho e capacidade de leitura antes de declarar sucesso.
5. Permitir compartilhar **somente o arquivo cifrado** pelo seletor do SO; o destino (Drive, iCloud, dispositivo etc.) é escolha do usuário.
6. Remover temporários e manter informação sobre última cópia verificada.

## Restauração segura

1. Selecionar arquivo local/remoto via document picker; copiar para área temporária privada.
2. Validar assinatura do formato, limites, KDF, tag AEAD, manifesto, versões e compatibilidade; senha incorreta = falha sem alteração.
3. Descriptografar/migrar em área temporária segura, executar `integrity_check`/validações de negócio e comparar contagens/saldos conhecidos.
4. Exibir prévia: data, versão, conta(s), número de registros e aviso de substituição; **não expor informação até autenticação apropriada**.
5. Criar ponto de restauração do cofre atual (criptografado), fechar conexões, trocar arquivos/transações de modo atômico, reabrir e verificar.
6. Ao falhar, manter banco anterior intacto; limpar temporários e registrar erro técnico sem segredo.

## Importação de dados externos

Importar CSV/OFX **não é restaurar**: usa parser com limites, mapeamento de colunas, validação de moeda/valor/data/sinal, prévia, aviso de possível duplicação e confirmação antes de aplicar. Registrar lote e origem para desfazer importação de maneira auditável. OFX é evolução P2, sujeito a biblioteca confiável.

### Riscos CSV

Entrada: tamanho máximo, limite de linhas/colunas, codificação, datas, números locais, strings longas, parsing como dados não como código. Saída: neutralizar fórmulas que iniciem com `=`, `+`, `-` e `@` ao abrir em planilhas, preservando possibilidade de importar depois (definir escaping explícito no formato exportado). Sem SQL montado por concatenação.

## Política de backup

MVP: exportação manual clara, lembrete após um intervalo configurável e teste de restauração. Automação para nuvem depende de integrações/limites de background de Android/iOS e não é promessa do MVP. Manter ao menos duas cópias em locais separados, com senha de backup fora do mesmo aparelho; oferecer teste de recuperação após backup.

## Situação do protótipo Android Kotlin — 12/12/2026

O protótipo isolado usa o envelope autenticado v1 já interoperável com o app TypeScript. A exportação lê e valida o livro SQLCipher e grava somente o JSON cifrado escolhido pelo usuário no seletor do Android; não exporta o arquivo SQLCipher nem cria cópia plaintext. A senha de recuperação é independente da senha local. O seletor usa URI fornecida pelo Storage Access Framework e o app não declara permissão ampla de armazenamento. O Backup automático do Android está desativado com `allowBackup=false` e regras explícitas de exclusão para nuvem, transferência entre aparelhos e dispositivos anteriores ao Android 12; isso não afeta a exportação e restauração manual pelo SAF.

A restauração abre apenas um arquivo que o usuário selecionou, limita a entrada a 20 MiB, autentica o envelope, valida o livro completo e apresenta uma prévia antes da criação do perfil. Ela só inicializa uma instalação sem perfil nem banco e nunca substitui um livro existente. O perfil e a base são criados com uma chave nova; a gravação inicial usa o restore transacional SQLCipher. Essa limitação mantém o caminho atual como transferência para um perfil novo, não como substituição ou merge de um perfil já aberto.

No AVD Android 37, a atividade debug exercitou validação, criação de perfil a partir de um envelope sintético, comparação do livro restaurado, exportação cifrada, senha errada e recusa de sobrescrita. CT-094 automatizou o ciclo Android/SAF: selecionou um envelope produzido por `encryptBook` no TypeScript, restaurou em perfil novo, exportou pela UI Kotlin, abriu o envelope exportado e comparou o livro inteiro no TypeScript; depois limpou o pacote isolado e restaurou o arquivo pela UI em outro perfil, confirmando persistência após reinício. Reexecutado em 12/12/2026 depois da política CT-121, terminou com `AVD_UI_BACKUP_ROUNDTRIP_SMOKE_PASSED`, sem alteração no ciclo manual. CT-095 confirmou pela UI que uma alteração no ciphertext é recusada com a senha correta e sem expor a prévia. CT-104 repetiu o fluxo com dois AVDs Android 37 distintos usando o livro demo e conferiu 12 movimentações e 3 contas após reinício e desbloqueio. Em 12/12/2026, CT-139 repetiu o transporte entre o AVD principal e um AVD descartável independente com uma fixture completa, cobrindo todas as coleções persistidas: comparou a exportação Kotlin integral com o TypeScript, restaurou no segundo AVD, reiniciou e desbloqueou o perfil e comparou uma nova exportação com o livro original. A transferência ocorreu localmente por ADB e usou somente dados sintéticos; ainda falta validar recuperação em telefone físico e com backup pessoal. O seletor acrescenta `.json` ao MIME `application/json`, então o nome padrão termina em `.cofrebackup.json`. Os roteiros limparam os dados do pacote Kotlin isolado e removeram os arquivos sintéticos; o AVD temporário também foi removido. A revisão humana de criptografia, formato, armazenamento e migrations segue obrigatória antes de usar backup pessoal. Em 16/12/2026, CT-194 repetiu o round-trip integral no AVD Android 37 com dados sintéticos: a restauração e exportação SAF foram comparadas com TypeScript antes e depois de recriar o perfil e reiniciar; `AVD_UI_BACKUP_ROUNDTRIP_SMOKE_PASSED`. A validação com backup pessoal e telefone físico continua pendente.

## Protocolo de compatibilidade

`format_version`, `db_schema_version`, versão de serialização, parâmetros KDF e conjunto de anexos. Se futuro formato for desconhecido, recusar e orientar atualização do app; nunca restaurar parcialmente sem confirmação/regras. Testes de rollback entre versões suportadas.

## Falhas tratadas

Espaço insuficiente, compartilhamento cancelado, senha incorreta, arquivo adulterado, arquivo gigantesco, exportação interrompida, app suspenso, rede indisponível, versão incompatível, migração que falha, duplicatas e dados corrompidos.


## Aditivo v2 — continuidade do modelo

Backups devem conter séries e versões, exceções, ocorrências materializadas, compras, obrigações, pagamentos, estornos, vínculos e revisões; após restauração não podem reaparecer parcelas previamente canceladas nem estornos duplicados. Recomputar projeções a partir da fonte restaurada e conferir checksums/constraints. Importações de planilha passam por etapa explícita de **classificação e conciliação**, com «LETREIRO» e «ZOKI» mantidos separados. Horário desconhecido continua `NULL`.

O parser Kotlin do backup interoperável também limita o plaintext a 8 MiB, rejeita chaves JSON repetidas e limita a profundidade estrutural a 64 níveis antes de validar o livro. CT-273 verifica no AVD a recusa de um documento com 65 níveis; isso reduz o risco de exaustão de pilha com arquivo adulterado.
