# Scanner Câmeras (Android)

App que varre o Wi-Fi, lista todos os aparelhos conectados e destaca as **câmeras IP**.

## Como ele identifica câmeras

- **ONVIF** (WS-Discovery): o protocolo padrão das câmeras IP. Se a câmera responde, é câmera com certeza.
- **RTSP** (portas 554/8554/10554): testa se tem um servidor de vídeo de verdade.
- **Portas típicas**: 37777 (Dahua/Intelbras), 34567 (XMEye/iCSee), 8000 (Hikvision), 5000 (Yoosee/ONVIF).
- **Painel web**: lê o cabeçalho e o título da página (Hikvision, Dahua, Intelbras, Yoosee, Tapo, Reolink…).
- **UPnP/SSDP**: nome e fabricante que o aparelho anuncia na rede.
- **MAC**: só em Androids mais antigos (o Android 10+ bloqueia a leitura).

Também reconhece roteador, iPhone, Chromecast/TV, impressora, PC, ESP32 e aparelhos Tuya.

Toque num aparelho para ver os detalhes, abrir o painel web ou **copiar o link RTSP** (para VLC, Sentinela Vision etc.).
O botão **Enviar** compartilha o relatório completo (Telegram, WhatsApp…).

## Gerar o APK pelo GitHub (sem instalar nada)

1. Crie um repositório novo no GitHub, por exemplo `scanner-cameras`.
2. Envie todos estes arquivos para a branch `main` (inclusive a pasta `.github`).
3. Vá na aba **Actions** e espere o "Gerar APK" ficar verde (~3–5 min).
4. Na aba **Releases**, baixe o `ScannerCam.apk` pelo celular e instale
   (permita "instalar apps de fontes desconhecidas").

Pelo terminal:

```bash
git init && git add . && git commit -m "Scanner de câmeras"
git branch -M main
git remote add origin https://github.com/SEU_USUARIO/scanner-cameras.git
git push -u origin main
```

## Compilar no PC (opcional)

Com o Android Studio: abra a pasta e clique em *Run*. Ou com Android SDK + Gradle 8.9: `gradle assembleDebug`.

## Observações

- O celular precisa estar no **mesmo Wi-Fi** das câmeras.
- Varre até 254 endereços (/24); leva cerca de 20–40 segundos.
- Algumas câmeras só aparecem como "TALVEZ" quando escondem tudo; abra o painel web para confirmar.
- Use só em redes suas ou com autorização.
