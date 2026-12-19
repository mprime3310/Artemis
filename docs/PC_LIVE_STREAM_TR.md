# USB ile PC Canlı Akış

[🇬🇧 English](PC_LIVE_STREAM.md) · [README’ye dön](../README_TR.md)

## Ne işe yarar?

OpenVCam, bilgisayardaki canlı görüntüyü USB üzerinden alır. Bir masaüstü penceresini, OBS sahnesini, PC’ye bağlı kamerayı veya Deep-Live-Cam gibi bir uygulamada işlenen videoyu göstermek için kullanabilirsin. Yayın Stüdyo’da görünür ve LSPosed/Vector kapsamında bulunan uyumlu Camera2/CameraX uygulamalarında kamera önizlemesinin yerini alabilir. Yetkili olduğun testler ve demolar için kullan. Ses aktarmaz, mikrofonu değiştirmez ve Android’e yeni bir sistem kamerası kaydetmez.

```text
PC görüntü kaynağı → FFmpeg gönderici → USB üzerinden ADB reverse → OpenVCam Stüdyo
                                                                 → kapsam içi kamera uygulaması
```

## Gereksinimler

- **PC Canlı Akış** düğmesi olan bir OpenVCam derlemesi. Düğme yoksa kurulu sürüm bu kılavuzu desteklemez.
- USB veri kablosu, telefonda açık USB hata ayıklama ve bilgisayara verilmiş ADB yetkisi.
- Linux PC’de Python 3 (ek Python paketi gerekmez), `adb` ve `libx264` içeren FFmpeg. `adb devices -l` ve `ffmpeg -encoders | grep libx264` ile kontrol edebilirsin.
- Bir kamera uygulamasında kullanmak için çalışan LSPosed/Vector kurulumu, etkin OpenVCam modülü ve hedef uygulamanın modül kapsamında olması gerekir. Yalnızca Stüdyo önizlemesi için başka bir uygulamayı kapsama almak gerekmez.

## İlk deneme: test deseni

OpenVCam reposunun kök klasöründen:

```sh
python3 tools/openvcam_bridge.py --test-pattern
```

1. **OpenVCam → Stüdyo → PC Canlı Akış** seç. **USB akışı bağlı** durumunu ve hareketli deseni bekle.
2. Kapsam içindeki bir kamera uygulamasında denemek için OpenVCam’in ana çıkış anahtarını açık tut. Yayın bağlandıktan sonra hedefi zorla durdurup yeniden aç; önce kamera önizlemesini kontrol et.
3. Göndericiyi `Ctrl+C` ile durdur. Stüdyo bekleme durumuna döner; yönlendirilen kamera önizlemesinde son kare kalmaz. Fiziksel kameraya dönmek için **PC Canlı Akış**’ı kapatıp hedef kamerayı yeniden aç.

## PC görüntü kaynağı seç

| Kaynak | Nasıl kullanılır? |
| --- | --- |
| Linux web kamerası veya sanal kamera | `v4l2-ctl --list-devices` ile yakalama aygıtını bul, `--device /dev/videoN` ile gönder. |
| KDE/GNOME Wayland’de OBS | OBS’de PipeWire ekran/pencere yakalama kaynağı ekle, paylaşacağın pencereyi veya ekranı seç, **OBS Sanal Kamera**’yı başlat ve V4L2 aygıtını göndericiye ver. `--x11`, yerel Wayland pencerelerini yakalamaz. |
| X11 ekranı veya ekran bölgesi | Masaüstü oturumundan `--x11` kullan. Bölge için `--display` ile başlangıç noktasını ve `--size` ile boyutu ver. |
| Dosya veya özel FFmpeg girdisi | Tırnak içindeki girdi seçeneklerini `--ffmpeg-input` ile ver. Yerel videonun doğal hızında yayınlanması için `-re` kullan. |
| Deep-Live-Cam | Live görünümünü aç ve **Virtual camera output** seçeneğini etkinleştir. Yapılandırılan kurulum I420 görüntüyü `/dev/video20`’ye yazar. |

```sh
# Web kamerası / OBS (videoN yerine yakalama aygıtını yaz)
python3 tools/openvcam_bridge.py --device /dev/videoN

# X11: x=100, y=100 noktasından başlayan bölge
python3 tools/openvcam_bridge.py --x11 --display :0.0+100,100 --size 1280x720

# Döngüde oynatılan yerel dosya
python3 tools/openvcam_bridge.py --ffmpeg-input='-re -stream_loop -1 -i sample.mp4'

# Yapılandırılan Deep-Live-Cam çıkışı
python3 tools/openvcam_bridge.py --device /dev/video20 --input-format yuv420p --size 1280x720
```

## Deneysel: aynı telefonda hibrit kamera

Bu ayarı yalnızca **aynı telefon** hem fiziksel kamerayı PC’ye gönderiyor hem de PC’den dönen görüntüyü kamera uygulamasında alıyorsa kullan. Test edilen cihazda scrcpy ve kamera uygulaması aynı fiziksel lensi paylaşamıyor. Birbirinin tersi olan lensleri kullan:

| scrcpy girdisi | Hedef kamera uygulamasında açılan lens | OpenVCam hibrit ayarı |
| --- | --- | --- |
| Ön | Arka | Arka |
| Arka | Ön | Ön |

1. scrcpy’yi istediğin lensle **720p / 30 FPS** başlat. Örnek: `scrcpy --video-source=camera --camera-facing=front --camera-size=1280x720 --camera-fps=30 --no-playback --no-window --v4l2-sink=/dev/video10`. Örnekte `/dev/video10` önceden hazırlanmış ve başka bir programın yazmadığı Linux loopback aygıtıdır.
2. Bu akışı PC uygulamana gir. Yapılandırılan Deep-Live-Cam kurulumunda `/dev/video10`’u girdi olarak seç ve `/dev/video20` çıkışını yukarıdaki komutla geri gönder. İşleme olmadan doğrudan denemek için göndericiye `/dev/video10`’u ver.
3. Telefonda **Ayarlar → Deneysel özellikler → Hibrit kamera (ön + arka)** bölümünden hedef uygulamanın lensini seç. **Hedef kamera uygulamasında da** o lense elle geç. OpenVCam ayarı bir filtredir; fiziksel lensi değiştirmez ve scrcpy’yi yapılandırmaz.

Nothing A063’te doğrudan scrcpy dönüşüyle iki zıt lens kombinasyonu da 720p/30 FPS’de doğrulandı. Sonuç cihaz ve uygulamaya göre değişebilir. Bu iki lensli kurulumda Deep-Live-Cam’in tam işleme zinciri test edilmedi. İkinci lens açılmıyorsa giriş için PC kamerası veya başka bir telefon kullan.

## Sorun giderme ve aktarım ayrıntıları

- **ADB telefonu görmüyor:** Kabloyu kontrol et, USB hata ayıklama iznini onayla ve `adb devices -l` çıktısında `unauthorized` yerine `device` göründüğünü doğrula. Birden fazla telefon varsa göndericiyi `ANDROID_SERIAL=<seri>` ile başlat.
- **Stüdyo bekliyor:** Göndericiyi açık bırak ve terminaldeki FFmpeg hatalarını kontrol et. USB’yi çıkarıp takınca reverse eşlemesini yeniden kurması için göndericiyi tekrar başlat. V4L2 kullanıyorsan kaynak çalışırken `v4l2-ctl -d /dev/videoN -D` yakalama yeteneği göstermeli.
- **Stüdyo çalışıyor, hedef kamera çalışmıyor:** LSPosed kapsamını, ana anahtarı, hibrit lens filtresini ve scrcpy’nin aynı fiziksel lensi tutup tutmadığını kontrol et. Stüdyo bağlandıktan sonra hedefi yeniden aç. Önizlemenin çalışması, fotoğraf/video kaydının ya da her kamera modunun çalışmasını garanti etmez.
- **`ADB reverse ... already exists`:** Önce diğer göndericiyi durdur. Eşlemeyi kendin yönetiyorsan `adb reverse localabstract:openvcam_usb tcp:27183` ile kurup göndericiyi `--no-adb` ile aç. İşin bitince yalnızca kendi eşlemeni `adb reverse --remove localabstract:openvcam_usb` ile kaldır.
- Gönderici yalnızca **PC’nin yerel döngü adresinde** dinler; varsayılan `127.0.0.1:27183` ve aynı anda tek alıcı desteklenir. OVC1 protokolü üzerinden **640×360 / 24 FPS H.264** taşınır. Android, ADB ile `localabstract:openvcam_usb` soketine bağlanır; Wi-Fi IP’si veya dışarıya açık bir port gerekmez. Gönderici normal kapanışta kendi eşlemesini kaldırır.
