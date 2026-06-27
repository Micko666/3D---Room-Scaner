# RoomScan 3D

Polycam-inspirisani 3D skener prostorija + **Street-View-stil 360° foto** za
**Samsung Galaxy S25+** (i bilo koji ARCore Depth telefon). Skenira sobu telefonom, gradi
gust **obojeni 3D point cloud** u realnom vremenu, exportuje ga, a prateći desktop alat ga
pretvara u **teksturirani mesh** za **Unity** i **Unreal Engine**. Pravi i **360° panorame**
vođenim hvatanjem kadrova i spaja ih u equirectangular sliku.

Sve je 100% besplatno i open-source (ARCore, Open3D, Gradle).

> ✅ **Verifikovano na uređaju** (**Galaxy S25+, SM-S936B, Android 16**): build, instalacija,
> oba ekrana za snimanje, galerija, 3D viewer i 360° viewer rade bez pada; ARCore Depth podržan.
> Vidi `docs/` za screenshot-e. (Spajanje 360 testirano viewer-om sa referentnom slikom; pun
> capture u pokretu radiš ti u osvetljenoj sobi.)

| Home | 3D skeniranje | 3D Viewer | 360° capture | 360° viewer |
|------|------|------|------|------|
| ![home](docs/screen_home.png) | ![scan](docs/screen_scan.png) | ![viewer](docs/screen_viewer.png) | ![pano](docs/screen_pano_capture.png) | ![panoview](docs/screen_pano_view.png) |

## Funkcije
**3D skeniranje**
- 📷 Skeniranje uživo sa kamera-stil record dugmetom, tajmerom i brojačem tačaka
- 🎯 **Raw Depth + confidence** filtriranje (Google-ov preporučeni put za 3D rekonstrukciju)
- 🎨 Obojeni point cloud (boja uzorkovana iz kamere po tački)
- 🔄 **Ugrađeni 3D viewer** — rotiraj/zumiraj/pomeraj sken prstima (otvara se i odmah posle snimanja)
- ⚙️ Preseti kvaliteta: **Fast / Balanced / High** + domet i veličina tačke
- 📤 Export: `.ply` + `.obj` na telefonu → `.obj`/`.glb`/`.fbx` na računaru

**360° foto (Street View stil) — premium capture**
- 🎯 Vođeno hvatanje — nišan u centru + tačke po sferi koje "pogađaš" pomeranjem telefona
- 🖼️ **Kadrovi ostaju zakačeni u prostoru** — oko tebe se gradi mozaik foto‑kartica (AR‑anchored)
- ⏱️ **Hold‑to‑capture** — prsten se puni ~0.5s dok držiš mirno, pa okida (oštrije slike)
- 🐢 **"Slow down"** upozorenje kad se krećeš prebrzo (sprečava mutne kadrove)
- ➡️ **Strelica** vodi do sledeće tačke kad nije u kadru
- ✅ **Evaluacija oštrine** (varijansa Laplacijana) — meki kadrovi = amber ivica; tap kartice = ponovo; review pre kreiranja
- 🧩 Spajanje preko **ARCore orijentacije** (bez feature-matching) → equirectangular `.jpg`
- 🔄 **360° viewer** — drag da gledaš okolo, pinch za zum

**Zajedničko**
- 🗂️ Galerija: tap = otvori (3D ili 360), + deljenje i brisanje
- 🧭 Coaching u realnom vremenu (status praćenja)

---

## Kako radi (arhitektura)

S25+ **nema LiDAR** (nijedan Galaxy ga nema). Zato se koristi **ARCore Raw Depth API**,
isti pristup koji Polycam koristi na Androidu: dubina se računa iz pokreta kamere +
ML modela, bez posebnog senzora. Raw Depth daje veću tačnost + confidence masku za
odbacivanje šuma.

```
  ┌─────────────────────────── TELEFON (Android app) ───────────────────────────┐
  │  ARCore Depth API  ──►  unprojekcija dubine u 3D  ──►  voxel fuzija (1 cm)    │
  │  (depth + kamera)       (world-space tačke + boja)     (PointCloudStore)      │
  │                                                            │                  │
  │                                              export ──►  scan.ply / scan.obj  │
  └──────────────────────────────────────────────────────────┼──────────────────┘
                                                              │  (adb / share)
  ┌─────────────────────────── RAČUNAR (tools/) ──────────────▼──────────────────┐
  │  reconstruct.py (Open3D):  čišćenje  ►  normale  ►  Poisson mesh  ►  trim     │
  │                            export:  .obj (+.mtl) / .glb / .ply               │
  └──────────────────────────────────────────────┬───────────────────────────────┘
                                                  ▼
                                       Unity  /  Unreal Engine
```

Ključni izvorni fajlovi:

| Fajl | Uloga |
|------|-------|
| `app/.../ar/DepthProcessor.kt`   | Raw depth + confidence → unprojekcija u 3D + boja iz kamere |
| `app/.../ar/PointCloudStore.kt`  | Voxel-hash fuzija (dedup + prosek boje), thread-safe |
| `app/.../render/*`               | OpenGL prikaz kamere i point clouda uživo |
| `app/.../ScanActivity.kt`        | ARCore sesija, capture petlja, scan UX, save |
| `app/.../MainActivity.kt`        | Galerija skenova, podrška uređaja, deljenje/brisanje |
| `app/.../ScanSettings.kt`        | Preseti kvaliteta (SharedPreferences) |
| `app/.../data/ScanRepository.kt` | Listanje/brisanje skenova, čitanje metapodataka |
| `app/.../ui/*`                   | Adapter galerije + bottom sheet podešavanja |
| `app/.../viewer/*`               | 3D viewer: PlyReader (učitavanje) + orbit kamera |
| `app/.../pano/PanoActivity.kt`   | 360° hvatanje: hold-capture, slow-down, strelica, redo, evaluacija |
| `app/.../pano/TileRenderer.kt`   | GL foto-kartice zakačene u prostoru (border po kvalitetu) |
| `app/.../pano/ImageQuality.kt`   | Oštrina kadra (varijansa Laplacijana) |
| `app/.../pano/PanoOverlayView.kt`| Elegantan overlay: nišan + hold prsten + strelica |
| `app/.../pano/PanoStitcher.kt`   | Spajanje kadrova u equirectangular sliku |
| `app/.../pano/PanoViewerActivity.kt` | 360° viewer (raycast equirectangular šejder) |
| `app/.../export/*`               | PLY (binarni) i OBJ export |
| `tools/reconstruct.py`           | Point cloud → mesh (Poisson) → OBJ/GLB/PLY |

---

## 1. Build aplikacije

### Varijanta A — Android Studio (preporučeno)
1. Otvori folder `3D cam` kao projekat (**Open**, ne Import).
2. Sačekaj Gradle sync. Android Studio koristi svoj ugrađeni JDK 17/21.
3. Poveži S25+ (USB, omogućen *Developer options → USB debugging*).
4. **Run ▶**.

### Varijanta B — komandna linija (bez Android Studija)
Na ovom računaru je detektovan **JDK 21** (Temurin, uz MCreator) i **Android SDK**.
Build se radi ovako (PowerShell, iz foldera projekta):

```powershell
$env:JAVA_HOME = "C:\Program Files\Pylo\MCreator\jdk"
.\gradlew.bat :app:assembleDebug
```

APK će biti u `app\build\outputs\apk\debug\app-debug.apk`. Instalacija na telefon:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb install -r app\build\outputs\apk\debug\app-debug.apk
```

> Napomena: sistemska Java je 24, koju Gradle 8.9 ne podržava. Zato gore eksplicitno
> postavljamo `JAVA_HOME` na JDK 21. Android Studio ovo rešava sam.

Prvi put kada se pokrene, app će možda tražiti instalaciju/azuriranje
**Google Play Services for AR** — dozvoli to.

---

## 2. Skeniranje sobe

1. Pokreni app → **Start Scanning**, dozvoli kameru.
2. Kreći se **polako**. Drži telefon ravno, prelazi preko zidova, poda, nameštaja.
3. Tačke se pune uživo (obojene). Brojač gore pokazuje broj tačaka.
4. Dugmad: **Pause/Resume**, **Clear**, **Export**.

**Saveti za kvalitet:**
- Dobro, ravnomerno osvetljenje (depth iz pokreta ne voli mrak/odsjaje/staklo).
- Spori, kontinuirani pokreti; izbegavaj nagle rotacije.
- Pređi istu površinu iz par uglova — fuzija prosečuje i čisti šum.
- Domet dubine je ~0.3–8 m (podešeno u `DepthProcessor.process`).

---

## 2b. 360° foto (Street View stil)

1. Pokreni app → **360 Photo**.
2. Poklopi centralni nišan sa **belom tačkom** i **drži mirno** ~pola sekunde dok se prsten
   ne napuni → kadar se uhvati i **ostaje zakačen u prostoru** kao kartica.
3. Ako se pojavi **"Slow down"**, uspori (kadar će biti oštriji). **Strelica** pokazuje ka
   sledećoj tački. Prati napredak `N / 22`.
4. Meki kadrovi dobiju **amber ivicu** — **tapni karticu** da je ponovo uslikaš.
5. **Create 360°** → ako ima mekih, ponudi „Recapture/Build"; pa spaja u equirectangular i
   otvara u 360 vjueru.
6. U galeriji: tap na panoramu = vjuer (drag = gledaj okolo, pinch = zum); deli kao `.jpg`.

> Stoj na istom mestu i samo **rotiraj** telefon (panorama pretpostavlja rotaciju oko jedne tačke).
> Spori, mirni pokreti = oštrije slike. Spajanje koristi ARCore orijentaciju (bez feature-matching-a).

---

## 3. Preuzimanje skena sa telefona

Export pravi dva fajla i otvara **Share** meni (pošalji sebi na Drive/Telegram/itd).
Fajlovi se takođe čuvaju lokalno na telefonu:

```
/Android/data/com.roomscan3d/files/scans/scan_YYYYMMDD_HHmmss.ply
                                          scan_YYYYMMDD_HHmmss.obj
```

Preuzimanje preko USB-a:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb pull /sdcard/Android/data/com.roomscan3d/files/scans ./scans
```

---

## 4. Point cloud → Mesh (desktop)

```powershell
cd tools
py -3.11 -m venv .venv ; .\.venv\Scripts\Activate.ps1   # Open3D voli Python 3.10/3.11
pip install -r requirements.txt

python reconstruct.py ..\scans\scan_20260624_120000.ply --engine unity
# ili za Unreal (Z-up, centimetri):
python reconstruct.py ..\scans\scan_20260624_120000.ply --engine unreal
```

Dobijaš `scan_..._mesh.obj`, `.glb` i `.ply` (vodonepropusni teksturirani mesh).

Korisne opcije:
- `--depth 11` — više detalja (sporije; 8–12).
- `--voxel 0.01` — predownsample za brže/čistije.
- `--trim 0.06` — agresivnije seče "izmišljene" delove meša.

> Ako `pip install open3d` padne na Python 3.12, napravi venv sa 3.11 (`py -3.11 ...`).

---

## 5. Import u Unity / Unreal

**Unity**
- `.glb` → instaliraj paket **glTFast** (Package Manager) pa prevuci fajl.
- `.obj` → radi direktno (Model importer).
- `.ply` point cloud → paket **Pcx** (Keijiro) za prikaz oblaka tačaka.

**Unreal Engine**
- `.obj` ili `.glb` → **File → Import** (Interchange/Datasmith).
- `.ply` point cloud → plugin **LiDAR Point Cloud** (ugrađen) → Import.

Za **FBX**: koristi priloženu Blender skriptu (Blender je besplatan):

```powershell
blender -b -P tools\to_fbx_blender.py -- scan_mesh.obj scan_mesh.fbx
```

---

## Ograničenja i sledeći koraci
- Bez LiDAR-a, dubina iz pokreta je manje precizna od iPhone Pro / pravog skenera;
  kvalitet jako zavisi od osvetljenja i sporog, temeljnog snimanja.
- Mesh teksturisanje je trenutno per-vertex boja (ne UV atlas). Za prave teksture
  može se dodati projekcija ključnih frejmova — vidi roadmap u kodu.
- Moguća proširenja: TSDF fuzija na telefonu, snimanje ključnih frejmova za
  fotogrametriju, loop-closure, on-device meshing.
```
