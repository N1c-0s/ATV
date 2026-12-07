# MonIPTV

Lecteur IPTV pour **Windows** et **Android / Android TV** : TV en direct, films et séries,
avec enregistrement et téléchargement des flux.

## Télécharger

Va dans **[Releases](../../releases/latest)** et prends :

- `MonIPTV.exe` pour Windows 10/11 (rien à installer) ;
- `MonIPTV.apk` pour Android 8 ou plus récent et Android TV.

Chaque modification envoyée sur `main` recompile automatiquement les deux versions (onglet **Actions**).

## Fonctions

- Connexion **Xtream Codes** (avec infos de l'abonnement) ou **playlist M3U** (lien ou fichier)
- 3 catégories : **TV en direct**, **Films**, **Séries** (épisodes classés par saison)
- Tris : derniers ajoutés, année, note, A → Z… et catégorie **Nouveautés (7 jours)**
- **Choix de la piste audio** et lecture du son Dolby (AC3, E-AC3, DTS) sur Windows grâce au module
  audio FFmpeg, téléchargé une seule fois à la demande (mode compatibilité avec barre de lecture)
- Favoris, recherche, fenêtre de chargement détaillée avec messages d'erreur clairs
- **Enregistrement** des chaînes en direct et **téléchargement** des films et épisodes
  - Windows : `Vidéos\MonIPTV`
  - Android : `Films/MonIPTV`

## Organisation du code

```
web/          Interface partagée par Windows et Android (HTML/JS + hls.js + mpegts.js)
main.go       Moteur Windows (Go, bibliothèque standard uniquement)
ffmpeg.go     Module audio Windows : analyse des pistes et conversion du son (FFmpeg)
android/      Application Android (Kotlin) : WebView + moteur local avec la même API
docs/         Notes techniques (plan du portage Android)
```

Les deux moteurs exposent la même API locale (`/api/config`, `/api/playlist`, `/proxy`,
`/api/record/*`), ce qui permet de garder une seule interface.

## Compiler soi-même

- **Windows** : installer [Go](https://go.dev/dl/), puis
  `go build -ldflags "-H=windowsgui" -o MonIPTV.exe .`
- **Android** : ouvrir le dossier `android/` dans Android Studio, puis *Build › Build APK*.

La clé de signature de l'APK (`android/app/moniptv.keystore`) est dans le dépôt pour que
les mises à jour s'installent par-dessus l'ancienne version. Le dépôt doit donc rester **privé**.
