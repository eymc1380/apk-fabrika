# Kelime Kovası

Aynı Wi-Fi ağında çok oyunculu kelime bulma oyunu.

## Kullanım
- **APK:** Host telefon "Wi-Fi Odası Kur" der; diğerleri QR/IP ile tarayıcıdan (`http://IP:49152`) veya APK'dan katılır.
- **PC:** `node server.js` → aynı ağdaki cihazlar `http://<PC-IP>:49152` adresini açar. Testler: `npm test`.

## Kurallar
- Herkes 100 puanla başlar. Tabela (kova) 100 ile başlar, **sadece azalır**, 0'ın altına inmez.
- Kelime değeri = kapalı harf × 2.
- Doğru harf: oyuncu −1, tabela −1, sıra devam. Yanlış harf: oyuncu −2, tabela −2, sıra geçer.
- Tahmin Et: doğruysa kalan değer (kapalı × 2) oyuncuya; yanlışsa oyuncu −5, tabela −5, sıra geçer.
- Son kapalı harf alınamaz; kelime başına 2 yanlış tahmin hakkı; 30 sn süre (aşım = pas).
- Herkes pas geçerse tur puansız biter. Skorlar 0'ın altına düşmez.
- Maç sonunda genel puan lideri kalan tabelayı alır; beraberlikte "Altın Kelime" (en fazla 2), sonra tabela bölüşülür.
- Kelime Bankası sekmesinden yeni kelime + ipucu eklenebilir.

APK, GitHub Actions ile derlenir (release: `kelime-kovasi-latest`).
