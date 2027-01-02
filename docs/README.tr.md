# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | [Português (Brasil)](README.pt-BR.md) | [Bahasa Indonesia](README.id.md) | **Türkçe** | [Español](README.es.md)

Vector Broadcast Guard, resmi Vector için arayüzsüz (headless) bir libxposed modülüdür. Başlatıcı simgesi veya uygulama arayüzü bulunmaz; arka planda bağlantısı kesilmiş yayın alıcı kayıtlarını temizler ve ADB artımlı yüklemelerinden sonra modül APK’larının Vector arka plan servisi tarafından görünür kalmasını sağlar. Vector’un kendisini değiştirmez.

## Özellikler

- **Alıcı temizliği** — Bir Vector alıcısının bağlantısı kesildiğinde Guard, Android’de kalan eski kaydı kaldırır. Böylece uygulama yükleme veya güncelleme sırasında bağlantısı kesilmiş alıcılara yayın iletilirken sistem sürecinde istisna oluşmasını önler.
- **APK yansıtma ve doğrulama** — Sistem tarafındaki izleyici, uygulamalar yüklendiğinde veya güncellendiğinde Guard’a bildirim gönderir. ADB artımlı yüklemesi bir modül APK’sını Vector arka plan servisinden gizlerse Guard, root erişimiyle APK’yı servisin bağlama ad alanına yansıtır ve kopyayı aslıyla doğrular.
- **Yansıtma koruma ve temizliği** — Arka plan servisi çalışmaya devam ediyorsa yazılım yeniden başlatmalarında yansımaları korur; normal tam güncellemelerde veya bir modül tamamen kaldırıldığında eski kopyaları siler.
- **Sıcak yeniden yükleme desteği** — Vector Broadcast Guard’ın kendi güncellemeleri de Vector’un sıcak yeniden yüklemesiyle kancaları güvenli şekilde yeniden uygulayabilir.

Bir güncellemeden hemen sonra sıcak yeniden yükleme yapılabilmesi, ilgili modülün kendi desteğine de bağlıdır.

## Gereksinimler

- `arm64-v8a` üzerinde Android 17 (API 37) veya üzeri (`minSdk = 37`, `targetSdk = 37`)
- Resmi Vector (libxposed API 102)
- Kapsam: sistem çerçevesi (`system`)
- Artımlı yüklemelerden sonra APK yansıtmak için root erişimi gereklidir.

## Kurulum

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) veya [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases) üzerinden imzalı sürüm APK’sını yükleyin.
2. Vector’un modül listesinde **Vector Broadcast Guard** modülünü etkinleştirin ve sistem çerçevesine (`system`) uygulayın.
3. Sistem çerçevesinin modülü yüklemesi için yazılım yeniden başlatması (soft reboot) yapın.
4. KernelSU veya başka bir root yöneticisinde **Vector Broadcast Guard** için root erişimi verin.

Bu modül arayüzsüz (headless) olduğundan kurulumdan sonra ana ekranda veya uygulama çekmecesinde herhangi bir ayar simgesi görünmez.

## Desteklenen diller

Vector Broadcast Guard, uygulama arayüzü olmayan bir headless modüldür; ancak README belgeleri **10 dilde** sunulmaktadır:

- Japonca, İngilizce, Korece, Basitleştirilmiş Çince, Geleneksel Çince, Rusça, Portekizce (Brezilya), Endonezce, Türkçe ve İspanyolca

Sayfanın üstündeki dil değiştirme çubuğunu kullanarak belgeleri tercih ettiğiniz dilde okuyabilirsiniz.

## Uyumluluk ve önyükleme döngüsü koruması

**Özellik bazlı DexKit analizi** — Guard, her özellik için hedef metotların yapısını doğrular ve yalnızca bu kontrolleri geçen özellikleri etkinleştirir; belirli bir cihaz modeline veya derlemeye bağlı kısıtlama yoktur. Normal başlangıçlarda kalıcı önbellek yeniden kullanılır; yalnızca işletim sistemi, ürün yazılımı veya modül güncellemesi sonrası önbellek geçersiz olduğunda analiz tekrarlanır.

**Önyükleme döngüsü koruması** — `SystemServerCrashGuard`, `system_server` başlangıç durumunu kalıcı olarak tutar ve başlangıçtan 50 saniye sonra sağlıklı olarak işaretler. Bu süreden önce art arda üç kez sonlanır ve her yeniden başlatma önceki başlangıçtan itibaren 600 saniye içinde gerçekleşirse, Guard bir sonraki başlangıçtan itibaren kanca kaydını otomatik olarak atlar. Modül sürümü, işletim sisteminin `Build.FINGERPRINT` değeri veya sıfırlama sayacı (`resetEpoch`) değiştiğinde kanca kaydı otomatik olarak yeniden başlar.

## Derleme

Yayın derlemeleri DEX kodunu ve kaynakları küçültmek için R8 kullanır ve yerel kütüphaneleri yalnızca `arm64-v8a` ile sınırlar; böylece APK boyutunu ve sistem sürecinde yerleşik DEX bellek kullanımını azaltır.

Birim testlerini ve lint denetimini çalıştırıp imzasız yayın APK’sı derleyin:

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

Yerel anahtarla imzalanmış ve doğrulanmış bir APK üretmek için şu betiği çalıştırın:

```sh
tools/build-release.sh
```

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
