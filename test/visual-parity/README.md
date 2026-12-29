# HTML ↔ Kotlin pixel-parity test

Bu qovluq orijinal HTML ekranı ilə Android/Kotlin ekranının screenshot-larını **ölçünü dəyişmədən, kəsmədən və avtomatik hizalamadan** müqayisə etmək üçündür.

## Vacib texniki qeyd

Hazırkı HTML2MP4 tətbiqində `app/src/main/java/com/nova/html2mp4/MainActivity.kt` HTML-i Android System WebView-də göstərir. Bu fayl HTML player-in native Kotlin ilə əvəzlənmiş versiyası deyil. Əvvəl ayrıca yaradılmış `com.nova.liquidglass` native layihəsi də hələ bu repozitoriyaya inteqrasiya edilməyib. Ona görə bu test qovluğu müqayisə alətlərini hazırlayır; native tətbiqdən real screenshot alınmadan HTML–Kotlin uyğunluğu barədə nəticə verilmir.

**Pixel-pixel 1:1 uyğunluq** fərqli render mühərrikləri ilə zəmanət edilə bilməz. HTML-də WebGL2, CSS `backdrop-filter`, brauzer şrift ölçüləri, GPU blur və Canvas animasiyaları var. Bunların Android Canvas/View ilə yenidən çəkilməsi anti-aliasing, rəng qarışığı, subpixel yerləşdirmə və blur nümunələrini dəyişə bilər. Həqiqi 1:1 tələb olunursa, görünüşü eyni Android System WebView/Chromium render yolunda saxlamaq lazımdır. Native Kotlin renderi seçilərsə, aşağıdakı test fərqləri ölçəcək, gizlətməyəcək.

## 1. Eyni Android cihazından screenshot al

Ən etibarlı müqayisə üçün HTML və Kotlin ekranlarını **eyni fiziki telefonda**, eyni ekran ölçüsü, DPI, orientasiya, immersive vəziyyət, şriftlər və media nümunələri ilə çəkin.

Android Debug Bridge (ADB) olan kompüterdə:

```bash
# Əvvəl HTML player-i lazımi vəziyyətdə açın:
bash test/visual-parity/capture_android.sh html

# Sonra Kotlin player-i eyni vəziyyətə gətirib çəkin:
bash test/visual-parity/capture_android.sh kotlin
```

Hər capture üçün PNG və cihaz metadatası `test/visual-parity/results/` qovluğuna yazılır. Skript `wm size`, `wm density`, Android versiyası, cihaz modeli və WebView paketini də saxlayır.

ADB istifadə etmədən də screenshot-ları Android-in standart screenshot funksiyası ilə götürə bilərsiniz; faylları `html.png` və `kotlin.png` adlandırın.

## 2. Piksel müqayisəsini işə sal

```bash
python -m pip install -r test/visual-parity/requirements.txt
python test/visual-parity/compare_screenshots.py \
  test/visual-parity/results/html.png \
  test/visual-parity/results/kotlin.png \
  --out-dir test/visual-parity/results/comparison
```

Standart `--tolerance 0` rejimi hər RGBA kanalında tam bərabərlik tələb edir. Skript:

- şəkil ölçülərini müqayisə edir; ölçü fərqlidirsə avtomatik resize etmir və exit code `2` qaytarır;
- fərqli piksellərin sayını və faizini hesablayır;
- kanal üzrə MAE, RMSE, maksimum kanal fərqi və PSNR hesablayır;
- qırmızı fərq xəritəsi (`difference.png`), overlay (`overlay.png`) və `report.json` yaradır;
- tam bərabərlik yoxdursa exit code `1` qaytarır; yalnız hər piksel tam bərabərdirsə exit code `0` olur.

Kiçik rəng fərqini statistik olaraq ayrıca görmək üçün `--tolerance 2` verilə bilər, lakin bu artıq sərt 1:1 test deyil. Yekun 1:1 meyarı həmişə `--tolerance 0` olmalıdır.

## 3. HTML-dən masaüstü Chromium baseline screenshot-u

Bu üsul ilkin layout yoxlaması üçündür; Linux Chromium screenshot-u Android WebView screenshot-u ilə eyni render mühiti deyil. Cihaz üzrə yekun qərarı eyni Android telefondan çəkilmiş iki screenshot əsasında verin.

```bash
python -m pip install -r test/visual-parity/requirements.txt
python -m playwright install chromium

# Ayarlar paneli açıq:
python test/visual-parity/capture_reference.py \
  app/src/main/assets/index.html --state settings \
  --output test/visual-parity/results/html-settings.png

# Player görünüşü:
python test/visual-parity/capture_reference.py \
  app/src/main/assets/index.html --state player \
  --output test/visual-parity/results/html-player.png
```

Başqa HTML faylını (məsələn, ayrıca verilmiş Liquid Glass HTML faylını) müqayisə etmək üçün `app/src/main/assets/index.html` yerinə onun tam yolunu verin. Viewport və DPR-ni telefonun həqiqi dəyərlərinə uyğun `--width`, `--height`, `--dpr` parametrləri ilə dəyişin.

## 4. Müqayisədən əvvəl yoxlama siyahısı

1. Hər iki screenshot eyni fiziki ölçüdə olmalıdır; heç bir resize/crop etməyin.
2. Hər iki tətbiq eyni orientasiyada və eyni immersive/status/navigation bar rejimində olmalıdır.
3. Eyni musiqi, albom şəkli, fon, LRC, rəng mövzusu, 9:16/16:9 seçimi və eyni player vəziyyəti istifadə olunmalıdır.
4. Animasiya screenshot-u üçün eyni zaman nöqtəsi seçilməlidir. WebGL, EQ, marquee və LRC animasiyası hər frame dəyişə bilər.
5. Eyni cihaz, Android versiyası, System WebView versiyası, ekran DPI-si və rəng rejimi istifadə edilməlidir.
6. Müqayisə nəticəsində yalnız `report.json`-dakı `strict_pixel_match: true` 1:1 uyğunluq sayılır.

Screenshot-lar böyük ola biləcəyindən `results/` Git-ə əlavə edilmir.
