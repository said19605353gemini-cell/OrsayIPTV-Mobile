# OrsayIPTV-Mobile (Android Kumanda & M3U Yükleyici APK)

Samsung 2014 H-Serisi (**Orsay OS**, ör. `UE48H5103` / `UE48H5203`) televizyonlarda çalışan [OrsayIPTV](https://github.com/said19605353gemini-cell/OrsayIPTV) uygulaması için **Android cep telefonu kumandası, canlı yayın izleyicisi ve M3U listesi yükleyip USB'ye indiren** yardımcı mobil uygulama (`.apk`).

## Özellikler
- **Tam Telefon Kumandası:** Yukarı/Aşağı/Sol/Sağ/OK, Kutucuk Ana Ekranı, Geri, Kanal +/-, Oynat/Durdur, Tam Ekran, Renkli Tuşlar (Ara, 16:9 Oran, Favori, Ayarlar).
- **Telefondan M3U Yükle → USB'ye İndir & Kutucuk Oluştur:**
  - Android dosya seçicisinden `.m3u` / `.m3u8` dosyası seçebilir veya M3U URL / metin yapıştırabilirsiniz.
  - Yüklenen liste PC köprüsü (`192.168.1.6:8787`) üzerinden hem `lists/` klasörüne hem takılı **USB belleğe (`F:\`, `F:\lists\`, `F:\OrsayIPTV\lists\`)** indirilir ve TV'de anında **yeni kare kutucuk menü** olarak açılır.
- **Doğrudan Wi-Fi UPnP / DLNA Kontrolü:** PC kapalıyken bile telefondan doğrudan Samsung TV (`192.168.1.9:7676`) donanım sesi, sessiz modu ve DLNA yayın aktarımı yapılabilir.
- **Kutucuk & Kanal Değiştirme + Canlı Yayın İzleme:** TV'deki kutucuklar ve kanallar telefon ekranında listelenir; tek dokunuşla TV'de açılır veya telefon ekranında izlenir.

## Varsayılan Ağ Ayarları
- **PC Köprü Sunucusu (`tv_kumanda`):** `http://192.168.1.6:8787`
- **Samsung TV IP (UPnP / DLNA):** `192.168.1.9`
*(Uygulama içi **Ayarlar** sekmesinden istediğiniz zaman değiştirip kaydedebilirsiniz.)*

## Kurulum
1. **Releases** sayfasından `OrsayIPTV-Kumanda.apk` dosyasını indirip Android telefonunuza kurun.
2. PC'de `OrsayIPTV` klasöründeki `kumandayi_baslat.bat` dosyasını çalıştırın.
3. Telefon ve TV'nin aynı Wi-Fi/modem ağında olduğundan emin olup uygulamayı açın.
