# myFinance Mobile — implementação para validação

Aplicativo de registros financeiros manuais, offline e sem backend ou integração bancária. Início mostra o mês atual e o próximo; Movimentações abre no mês atual. A aba Perfil mostra o identificador de acesso, permite editar o nome de exibição e reúne os atalhos de segurança e backup. Organizar reúne operações e cadastros descritos em [docs/20](../docs/20-implementacao-registros-locais.md).

## Registros locais

O perfil local começa sem movimentos, contas ou saldo de abertura e pede apenas os dados de acesso. A aba Perfil mostra esse identificador, permite editar o nome de exibição e abre segurança/backup ou bloqueia a sessão. O perfil traz cinco classificações de categoria (Projeto, Imprevisto, Lazer/saideira, Recorrente e Extra), sem criar qualquer evento ou saldo. Entradas/saídas podem ser marcadas como débito, Pix, transferência, dinheiro físico ou crédito em cartão cadastrado. Dinheiro físico compõe o saldo total e permanece separado do digital; contas individuais são opcionais. Os dados sintéticos existem apenas em verificações isoladas.

A navegação usa `expo-symbols` (`~58.0.5`) com Material Symbols no Android/web e SF Symbols no iOS. Os ícones mantêm rótulos textuais para navegação acessível.

Os registros ficam em um cofre local protegido em build nativo próprio com SQLCipher, senha, biometria opcional e backup cifrado. Não funciona no Expo Go nem usa SQLite sem cifra como alternativa. O aplicativo bloqueia a sessão ao sair do primeiro plano.

Na criação do perfil, é possível ativar o desbloqueio biométrico do Android. O sistema pede a confirmação; se a biometria for cancelada ou não estiver disponível, o perfil é criado e a senha local continua valendo. A chave biométrica é protegida pelo SecureStore com autenticação nativa.

O modo nativo é uma implementação para validação. **Não inserir dados reais até concluir a POC em aparelho e a revisão humana obrigatória.** Os testes Node/Jest e a exportação Metro não certificam o armazenamento nativo.

## Executar o aplicativo

Requer Node.js 22.13 ou mais recente e npm compatível com o lockfile.

```powershell
npm ci --ignore-scripts
npm run web
```

O navegador não abre nem cria perfis protegidos. Para usar os registros locais, instale o build nativo e crie ou desbloqueie o cofre.

No Android, dependências nativas exigem development build próprio. Expo Go não executa o modo protegido. Com JDK, Android SDK e aparelho/emulador configurados:

```powershell
node scripts/expo.mjs prebuild --platform android --no-install
node scripts/expo.mjs run:android
```

O prebuild gera arquivos nativos ignorados pelo Git. Revisar os plugins e a configuração gerada antes de distribuir. `expo.sqlite.useSQLCipher=true` é necessário, mas a comprovação exige executar o binário.

## Verificações

```powershell
npm test
npm run typecheck
npm run lint
npm run bundle:android
npm run bundle:web
```

São 111 testes Node de domínio/aplicação/persistência/backup/CSV e 46 testes de interface (157 no total). Todos passaram em 14/11/2026. A suíte usa SQLite real apenas com dados sintéticos para testar schema, FKs e transações; a criptografia de testes usa o provedor Node, e a interface simula os serviços nativos. Há cobertura de migrations transacionais, categorias padrão com vínculos preservados, perfil auditado, Pix/transferência/dinheiro físico, livro sem movimentos ou conta, reserva no caixa geral e projeção diária.

O fluxo `.maestro/native-security-proof.yaml` verifica o armazenamento com bancos sintéticos isolados em build de desenvolvimento. A prova nativa foi executada manualmente no emulador Android; Maestro não está instalado e `npm run test:e2e` não foi executado. Não executar esse fluxo em um perfil com dados que se deseja conservar.

Em build de desenvolvimento, **Verificar proteção do aparelho** passou no emulador: runtime SQLCipher, recusa sem chave/com chave errada, reabertura, restauração com outra chave e adulteração do backup. Biometria, interrupções, seletor de apps, compartilhamento e recuperação em outro aparelho exigem verificação manual adicional.

## Dados e recuperação

Dinheiro é salvo em centavos BRL e quantidades usam seis casas decimais exatas na unidade cadastrada. Datas do fato, vencimento, previsão e pagamento são distintas; horas desconhecidas ficam vazias. Meses anteriores à base não recebem abertura inventada.

O custo tido na produção é informado pelo usuário. Estoque controla quantidades; não calcula média/FIFO e não gera pagamento ao consumir material. Recorrências nos dias 29–31 usam o último dia se necessário e retomam o dia solicitado nos meses seguintes.

Backup cifrado contém livro, vínculos e histórico e exige senha de recuperação independente do dispositivo. CSV é relatório legível sem cifra: tem prévia, validação e identificação por ID, mas não transporta toda a estrutura nem restaura parcelas/transferências. Há um [modelo sintético](examples/movimentos-modelo.csv).

## Dependências e limites

### Arquivos de ambiente

O modelo versionado é `.env.example`. Os arquivos locais `.env.development` e `.env.production` ficam na pasta `mobile` e são ignorados pelo Git, assim como `.env` e variantes locais. No checkout novo, copie o modelo para o ambiente necessário. A única configuração atual é `EXPO_NO_TELEMETRY=1`; não há API/backend que exija credenciais.

Chaves SQLCipher são geradas aleatoriamente por perfil no aparelho e protegidas por senha/biometria; senhas de recuperação são fornecidas pelo usuário. Elas não pertencem aos arquivos de ambiente. Valores `EXPO_PUBLIC_*` são incorporados ao aplicativo e não servem para guardar segredos. A configuração de produção não substitui os gates de segurança e validação nativa.

Na instalação npm de 14/11, a árvore reportou **31 avisos: 1 baixo e 30 moderados**, sem alto/crítico. Não foi aplicada correção automática. Revisar os avisos e a compatibilidade nativa antes de uso pessoal; ver detalhes e pendências em [docs/20](../docs/20-implementacao-registros-locais.md).

O APK release ARM64+x86_64 atual foi compilado com a aba Perfil e sua assinatura v2 foi verificada. Ele não foi instalado no AVD para evitar aplicar a migration v2 ao banco pessoal antes da revisão humana. Uma prova nativa anterior em AVD x86_64 usou bancos sintéticos isolados; o manifesto não solicita Internet nem rede local, mas declara permissões adicionais de módulos Expo (`SYSTEM_ALERT_WINDOW`, `DETECT_SCREEN_CAPTURE` e mídia legada), que devem ser revisadas antes de registrar dados reais. Não foi testado em telefone físico e Maestro não está instalado. O APK usa assinatura de debug e não serve para distribuição. A prova nativa anterior não substitui testes de biometria, interrupções, bloqueio visual ou recuperação em outro aparelho.
