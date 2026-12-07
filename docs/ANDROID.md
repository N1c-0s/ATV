# MonIPTV — plan de portage Android

## Principe : une seule interface, deux « moteurs »

L'interface (`web/index.html`) est déjà partagée et s'adapte aux écrans de téléphone.
Seule la partie « moteur » change selon la plateforme :

| Rôle | Windows (fait) | Android (à faire) |
|---|---|---|
| Fenêtre | Edge en mode application | `WebView` Android |
| Fichiers de l'interface | intégrés dans l'exe (Go `embed`) | dossier `assets/` + `WebViewAssetLoader` |
| Moteur (API ci-dessous) | serveur local Go (`main.go`) | Kotlin, via `shouldInterceptRequest` |
| Enregistrements | `Vidéos\MonIPTV` | `Movies/MonIPTV` (MediaStore), service au premier plan |
| Lecture | hls.js / mpegts.js | idem, puis lecteur natif Media3 (ExoPlayer) en option |

## Contrat d'API que le moteur Android doit reproduire

Le moteur Android doit reproduire exactement ces points d'accès, sans aucun changement de l'interface :

- `GET/POST /api/config` : favoris, dernière playlist, tri, User-Agent (JSON)
- `POST /api/playlist {url}` : télécharge une adresse et la renvoie en flux, avec l'en-tête `X-Total` ; erreurs en texte clair (messages de `friendly()`)
- `GET /proxy?u=…` : relaie un flux ; réécrit les playlists HLS ; transmet les en-têtes `Range`
- `POST /api/record/start {name,url}`, `POST /api/record/stop {id}`, `GET /api/record/list`
- `POST /api/openfolder` : ouvre le dossier des enregistrements
- `POST /api/ping` : inutile sur Android (réponse vide)

## Étapes

1. Projet Android Studio (Kotlin, minSdk 24) avec une activité plein écran contenant la `WebView`.
2. Copier `web/` dans `app/src/main/assets/web/`.
3. Moteur Kotlin (OkHttp) : config en `SharedPreferences`, `/api/playlist`, `/proxy` avec réécriture HLS (même logique que `rewriteM3U8`).
4. Enregistrements : `ForegroundService` + notification « Enregistrement en cours » ; même logique HLS que `recordHLS`.
5. Plein écran vidéo, rotation, bouton retour (retour de la série vers la liste, puis quitter).
6. Lecteur natif Media3 en option : meilleure prise en charge des codecs (AC3, HEVC) et de l'image dans l'image.
7. Android TV : navigation à la télécommande (éléments focusables), bannière pour le lanceur.
8. Compilation de l'APK : GitHub Actions (gratuit, fichier de workflow fourni) ou Android Studio.

## Ce qui est déjà prêt

- L'interface s'adapte aux téléphones (vidéo en haut, liste en dessous, boutons en icônes).
- Toute la logique d'affichage (3 catégories, tris, nouveautés, favoris, progression) est dans l'interface partagée.
