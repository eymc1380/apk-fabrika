# Kelime Kovası

Aynı Wi-Fi ağında çok oyunculu kelime bulma oyunu.

## Kullanım
- **APK:** Host telefon "Wi-Fi Odası Kur" der; diğerleri QR/IP ile tarayıcıdan (`http://IP:49152`) veya APK'dan katılır.
- **PC:** `node server.js` → aynı ağdaki cihazlar `http://<PC-IP>:49152` adresini açar. Testler: `npm test`.

## Kurallar
- Herkes 100 puanla başlar. Her kelimede bir **Tabela** vardır; başlangıç değeri **kapalı harf × 2** (İSTANBUL = 16).
- Oyuncunun ödediği puanlar Tabela'ya akar: doğru harf −1 (sıra kalır), yanlış harf −2 (sıra geçer), yanlış tahmin −5 (sıra geçer).
- **Tahmin Et** doğruysa Tabela'daki tüm birikim o oyuncuya geçer; hata yapan, hatasını doğru tahminle geri alabilir.
- Kimse bilemezse (herkes pas / tahmin hakları bitti) Tabela sonraki kelimeye devreder.
- Son kapalı harf alınamaz; kelime başına 2 yanlış tahmin hakkı; 30 sn süre (aşım = pas). Puanlar 0'ın altına düşmez.
- Maç sonunda en yüksek puanlı kazanır; beraberlikte "Altın Kelime" (en fazla 2). Son kelimeden devreden Tabela lidere gider.
- Kelime Bankası sekmesinden yeni kelime + ipucu eklenebilir.

APK, GitHub Actions ile derlenir (release: `kelime-kovasi-latest`).
