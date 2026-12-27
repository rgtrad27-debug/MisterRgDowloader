# Mister Download (Android) — MisterRgDowloader

Versão Android do **Mister Download Manager**, com uma aba **Música** para
baixar músicas em MP3 e reconhecer o que está tocando.

Requer Android 10+ (minSdk 29). Os arquivos baixados vão para
`Downloads/MisterDownload`.

## Aba Música (novo na 0.7.0)

- **Baixar de um link**: cole um link do YouTube, SoundCloud, Vimeo e da
  maioria dos outros sites (o motor é o yt-dlp, que suporta mais de mil
  sites) e baixe como **MP3** na melhor qualidade, com capa e informações
  (artista/título/álbum) embutidas — ou o **melhor vídeo/áudio original**.
- **Baixar pelo nome**: digite “música e artista” e o app busca e baixa o
  MP3, mesmo sem link.
- **Reconhecer o que está tocando**: o app ouve ~12 segundos pelo microfone
  (ou usa um arquivo de áudio que você escolher) e identifica a música pelo
  serviço **AudD**, mostrando artista, título, álbum e link, com botão para
  baixar aquela música em MP3. As últimas reconhecidas ficam num histórico.
- **Compartilhar um link** de outro app para o Mister Download agora oferece
  “Baixar” ou “Música (MP3)”.
- Em **Ajustes → Sobre** há o botão **Atualizar o yt-dlp**, para quando um
  site mudar e parar de baixar: ele busca a versão estável mais nova do
  motor sem precisar reinstalar o app.

### Token da AudD (reconhecimento)

O reconhecimento precisa de um token **seu** da AudD — nenhum token vem
embutido no app:

1. Abra <https://audd.io/> e crie uma conta (as primeiras consultas são
   gratuitas; confira as condições atuais no site).
2. Copie seu `api_token` no painel da AudD.
3. No app, abra a aba **Música**, cole o token no campo “Token da AudD”.
   Ele fica salvo só neste celular.
4. Toque em **Ouvir e reconhecer**, deixe a música tocando perto do celular
   e aguarde. Sem token, o app avisa em vez de falhar.

### Limites reais

- “Qualquer site” não existe literalmente: conteúdo com **DRM** (ex.:
  streaming protegido), atrás de **login pago**, removido ou de sites que
  bloqueiam o yt-dlp não pode ser baixado. Para o resto, manter o yt-dlp
  atualizado (botão em Ajustes) ajuda muito.
- “Qualquer áudio” também tem limite: o reconhecimento depende do catálogo
  da AudD, de conexão com a internet e de um trecho audível da música
  (conversa por cima, som muito baixo ou músicas fora do catálogo podem não
  ser reconhecidas). Arquivos de áudio têm limite de 10 MB no envio, e os
  primeiros ~12 segundos são os que contam.
- Baixe apenas conteúdo que você tem direito de baixar e respeite os termos
  de cada site.

## Compilar

1. **Android Studio**: abra esta pasta, deixe sincronizar (Gradle 8.9 /
   JDK 17) e use Run ▶ ou Build > Build APK.
2. **Sem Android Studio (GitHub)**: envie **o conteúdo desta pasta** (o
   projeto na raiz do repositório, com `settings.gradle.kts` e `app/`) para
   um repositório → aba **Actions** → workflow **“Build Mister RG
   Downloader APK”** → baixe o artefato
   **`Mister-RG-Downloader-debug-apk`**.
3. **Linha de comando** (JDK 17 + Android SDK 34 instalados):
   `gradle :app:assembleDebug` gera
   `app/build/outputs/apk/debug/app-debug.apk`.

## Extensão → Android

| Extensão | Android |
|---|---|
| Captura downloads, cancela os do navegador | Navegador interno recebe downloads via `DownloadListener` |
| Entrega ao app de desktop (native messaging) | Motor próprio: 4 conexões, pausar/retomar, fila, repetir, notificação |
| Regras: tipos, sites, endereços, tamanho mínimo, pausar no site | Ajustes + folha “Esta página”; motivo mostrado quando fica com o sistema |
| Botão direito: baixar link / todos / selecionados | Pressionar e segurar link, menu ⋮, compartilhar (“Baixar com Mister Download”, com opção Música MP3) |
| Coletor de links | Diálogo com lista de seleção |
| Mídia nesta página (sniffing, HLS/DASH, DRM/ao vivo) | Sniffer em `shouldInterceptRequest` + sondagem de manifesto |
| Botão de baixar sobre vídeos + qualidades/áudio/filtros/legendas/trecho | Overlay `assets/mdm.js` + folha de qualidades via yt-dlp |
| Imagens nesta página (filtros de tamanho/tipo) | “Esta página” → Encontrar imagens |
| Aba Downloads do popup (busca, filtros, ações) | Aba Downloads |
| Outro MDM (servidor): parear, adicionar, listar, agir, esquecer | Ajustes → Enviar downloads para (certificado fixado por impressão digital) |
| Proxy | Ajustes → Proxy (downloads, yt-dlp e WebView) |
| Torrents / magnet | Entregues a um app de torrent instalado |
| — | Aba **Música**: MP3 por link ou por nome; reconhecer pelo microfone/arquivo (AudD) |

## Notas

- O yt-dlp vem embutido via youtubedl-android (GPL-3.0) e pode ser
  atualizado dentro do app (Ajustes → Atualizar o yt-dlp).
- Downloads de música/vídeo com formato escolhido (MP3 etc.) são feitos
  neste celular mesmo com um servidor pareado, porque o servidor só recebe
  o endereço puro.
