# QuestRoomScan — Quest 3 → mesh fajl na PC

Unity (6.x) + **Meta MR Utility Kit (MRUK)** aplikacija koja na **Quest 3** učita sken
sobe (**Global Mesh**) i exportuje ga kao **`.obj` + `.ply`** u storage headseta, pa ga
povučeš na PC sa `adb pull`. Sve besplatno (Unity Personal + Meta XR SDK).

> Projekat je već kreiran (Unity 6000.3.16f1) sa Meta XR Core + MRUK v203 u
> `Packages/manifest.json`, i sa `Assets/Scripts/RoomMeshExporter.cs`.

---

## 0. Preduslov: skeniraj sobu na Questu
Na Quest 3: **Settings → Physical Space → Space Setup → Set Up** → prošetaj pogledom po
sobi da napravi **room scan / global mesh**. (Bez ovoga MRUK nema šta da učita.)

---

## 1. Otvori projekat
1. **Unity Hub → Add → Add project from disk →** izaberi folder `QuestRoomScan`.
2. Otvori ga sa **6000.3.16f1**. Sačekaj da Package Manager povuče **Meta XR Core + MRUK**
   (prvi put traje par minuta, povlači sa `npm.developer.oculus.com`).

## 2. Meta podešavanja (jedan klik)
Pojaviće se **Meta XR Project Setup Tool** (ili: *Edit → Project Settings → Meta XR*).
Klikni **Fix All** pa **Apply All** — to podesi Android, OpenXR, Quest feature i dozvole.

## 3. Sastavi scenu (Building Blocks)
Meni **Meta → Tools → Building Blocks** (ili *GameObject → Building Blocks*), dodaj:
- **Camera Rig**
- **Passthrough** (da vidiš sobu uživo)
- **Mixed Reality Utility Kit** (dodaje MRUK u scenu)

U **MRUK** komponenti:
- **Scene Settings → Scene Data Source = Device**
- Uključi **Global Mesh** (postavi *Global Mesh Prefab*, ili čekiraj *Load Global Mesh*).
  > Global Mesh prefab mora imati `MeshFilter` (npr. Meta-ov `GlobalMesh`/`EffectMesh`
  > prefab) — exporter skuplja sve `MeshFilter`-e u sobi.

Napravi prazan GameObject **RoomScanner** → **Add Component → Room Mesh Exporter**.
Sačuvaj scenu kao `Assets/Scenes/RoomScan.unity` i dodaj je u **File → Build Settings**.

## 4. Build & Run na Quest
Quest je povezan (USB, dev mode). **File → Build Settings → Android → Build And Run**
(`Ctrl+B`). Prvi build traje. Aplikacija se sama pokrene u headsetu.

U headsetu: dozvoli *spatial data*. Učita se tvoj sken; lebdeći tekst pokaže
**„Exported ✓ … verts/tris"**. Dugme **A** (desni kontroler) = ponovi export.

## 5. Povuci fajl na PC
```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
# package name je iz Player Settings (default com.DefaultCompany.QuestRoomScan)
& $adb shell ls /sdcard/Android/data/com.DefaultCompany.QuestRoomScan/files
& $adb pull /sdcard/Android/data/com.DefaultCompany.QuestRoomScan/files ./quest_scans
```
Dobiješ `roomscan_YYYYMMDD_HHmmss.obj` i `.ply` → učitaj u **Unity/Unreal/Blender**.
(Koordinate su već konvertovane u standardni right‑handed sistem.)

---

## Napomene / sledeći nivo
- **Global Mesh** je sobni mesh koji Quest pravi tokom Space Setup‑a — solidan, ali grub.
- Za **gušći/detaljniji** sken: **Depth API + TSDF** rekonstrukcija (kao open‑source
  [QuestRoomScan](https://github.com/arghyasur1991/QuestRoomScan)) ili passthrough
  teksturisanje — to je sledeća iteracija ako želiš realističniji rezultat.
- Package name promeni u **Edit → Project Settings → Player → Identification** ako želiš
  (npr. `com.roomscan3d.quest`); onda i `adb` putanja koristi taj naziv.
