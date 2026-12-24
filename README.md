<p align="center"><img src="brand/tvoila-logo-dark.png" alt="TVoilà" width="480"></p>

# TVoilà

Lecteur IPTV pour **Windows** et **Android / Android TV** : TV en direct, films et séries,
avec guide des programmes, reprise de lecture et enregistrement.

**Créé par N1c-0s.**

> TVoilà est uniquement un lecteur : il ne fournit, n'héberge ni ne vend aucune chaîne.
> Chaque utilisateur est responsable des playlists et abonnements qu'il y ajoute.

## Télécharger

Va dans **[Releases](../../releases/latest)** :

| Plateforme | Fichier | Pour |
|---|---|---|
| 💻 Windows | `TVoila-Windows.exe` | Windows 10 et 11, rien à installer |
| 📱 Android | `TVoila-Android.apk` | Téléphones et tablettes Android 8+ |
| 📺 Android TV | `TVoila-AndroidTV.apk` | Android TV, Google TV, Fire TV, box Android |
| 🥽 Meta Quest | `TVoila-MetaQuest.apk` | Quest 2, 3, 3S, Pro (SideQuest ou gestionnaire de fichiers) |
| 🐧 Linux | `TVoila-Linux-amd64.deb` / `TVoila-Linux-arm64.deb` | Debian, Ubuntu, Mint, Raspberry Pi OS : `sudo apt install ./TVoila-Linux-amd64.deb` |

Chaque modification envoyée sur `main` recompile automatiquement toutes les versions (onglet **Actions**).

## Fonctions

- **Comptes** Xtream Codes (avec état de l'abonnement) ou playlists M3U, plusieurs comptes possibles
- **Accueil** : reprendre la lecture, chaînes favorites avec programme en cours, nouveautés
- **TV en direct, Films, Séries** (épisodes par saison), tris, favoris, catégorie « Nouveautés »
- **Recherche globale** (Ctrl K) dans les chaînes, films et séries
- **Guide des programmes** (Xtream) : émission en cours et suivante, programme de la journée
- **Reprise de lecture** des films et épisodes, épisodes déjà vus
- **Zapping** : Page ↑/↓ sur PC, flèches ou touches chaîne sur la télécommande, boutons ⏮ ⏭
- **Catégories masquées** et **contrôle parental** par code PIN (catégories adultes verrouillées d'office)
- **Enregistrement** des chaînes, **téléchargement** des films/épisodes, **enregistrement programmé** depuis le guide
- **Choix de la piste audio** ; son Dolby (AC3/E-AC3/DTS) via FFmpeg (module téléchargé à la demande sur Windows, intégré sur Android)
- **Diffuser vers une TV sans rien y installer** (bouton 📺) : la TV (Samsung, LG, Sony, Philips…) ouvre une page
  dans son navigateur internet, saisit un code, et TVoilà (PC ou téléphone) y envoie les vidéos ; télécommande à l'écran,
  son converti par FFmpeg sur Windows si la TV n'a pas de son
- **Chromecast** depuis le lecteur Android
- **Portail MAC** (Stalker / boîtiers MAG) : adresse du portail + adresse MAC, en plus de Xtream Codes et M3U
- Bouton **Actualiser la playlist** avec le nombre de nouveautés
- **Diagnostic** quand une vidéo ne démarre pas après 5 s : codes E01 (pas d'Internet) à E07 (flux qui ne démarre pas)
- **Menu d'options** (appui long sur OK, touche Menu, appui long au doigt, clic droit) : favoris, lire, reprendre, programme, enregistrer
- **Reprendre la lecture** : choix « Reprendre à … » ou « Depuis le début »

Enregistrements : `Vidéos\TVoila` (Windows), `Films/TVoila` (Android).

## Organisation du code

```
web/          Interface partagée par Windows et Android (HTML/JS + hls.js + mpegts.js)
main.go       Moteur Windows (Go) : fenêtre, relais des flux, enregistrements
ffmpeg.go     Module audio Windows (pistes, conversion du son)
resume.go     Reprise de lecture
schedule.go   Enregistrements programmés
castserver.go Diffusion vers le navigateur d'une TV (web/tv.html)
diag.go       Diagnostic des flux (codes E01 à E07)
stalker.go    Portail MAC (Stalker) : jeton, listes, liens de lecture
android/      Application Android (Kotlin) : WebView + moteur local avec la même API, lecteur Media3
brand/        Logo, icônes et bannière (SVG et PNG)
docs/         Notes techniques
```

Les deux moteurs exposent la même API locale (`/api/config`, `/api/playlist`, `/proxy`,
`/api/record/*`, `/api/resume`, `/api/schedule*`), ce qui permet de garder une seule interface.

## Compiler soi-même

- **Windows** : installer [Go](https://go.dev/dl/), puis
  `go build -ldflags "-H=windowsgui" -o TVoila.exe .`
- **Android** : ouvrir le dossier `android/` dans Android Studio, puis *Build › Build APK*.

La clé de signature de l'APK (`android/app/moniptv.keystore`) est dans le dépôt pour que
les mises à jour s'installent par-dessus l'ancienne version. Le dépôt doit donc rester **privé**.

© 2026 N1c-0s
